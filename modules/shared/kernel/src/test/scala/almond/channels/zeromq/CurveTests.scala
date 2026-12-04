package almond.channels.zeromq

import java.nio.charset.StandardCharsets.UTF_8

import almond.channels.{Channel, ConnectionParameters, CurveKeys, Message}
import almond.kernel.install.Install
import almond.logger.LoggerContext
import almond.protocol.{Connection => JsonConnection, RawJson, Registration}
import almond.util.Secret
import cats.effect.IO
import cats.effect.unsafe.IORuntime
import com.github.plokhotnyuk.jsoniter_scala.core.{readFromArray, writeToArray}
import org.zeromq.{SocketType, ZMQ}
import utest._

import scala.concurrent.duration.{Deadline, DurationInt, FiniteDuration}

/** CurveZMQ transport encryption (JEP 145) */
object CurveTests extends TestSuite {

  private def msg(content: String) = Message(
    Nil,
    "header".getBytes(UTF_8),
    "parent_header".getBytes(UTF_8),
    "metadata".getBytes(UTF_8),
    content.getBytes(UTF_8)
  )

  private def contentOf(m: Message) = new String(m.content, UTF_8)

  private def read(
    conn: ZeromqConnection,
    channel: Channel,
    timeout: FiniteDuration
  ): IO[Option[Message]] = {
    def loop(deadline: Deadline): IO[Option[Message]] =
      conn.tryRead(Seq(channel), 100.millis).flatMap {
        case Some(Right((`channel`, m))) => IO.pure(Some(m))
        case Some(other) => IO.raiseError(new Exception(s"Unexpected read result: $other"))
        case None if deadline.isOverdue() => IO.pure(None)
        case None                         => loop(deadline)
      }
    loop(timeout.fromNow)
  }

  private def readOrFail(conn: ZeromqConnection, channel: Channel): IO[Message] =
    read(conn, channel, 10.seconds).flatMap {
      case Some(m) => IO.pure(m)
      case None    => IO.raiseError(new Exception(s"No message on $channel"))
    }

  private def connection(params: ConnectionParameters, bind: Boolean, name: String) =
    params.channels(
      bind = bind,
      ZeromqThreads.create(s"test-$name"),
      None,
      LoggerContext.nop,
      bindToRandomPorts = false,
      identityOpt = if (bind) None else Some(name)
    )

  /** Sends a heartbeat on the heartbeat channel, with its own context and socket */
  private def heartbeat(params: ConnectionParameters, keysOpt: Option[CurveKeys]): Boolean = {
    val context = ZMQ.context(1)
    val socket  = context.socket(SocketType.REQ)
    try {
      socket.setLinger(0)
      socket.setReceiveTimeOut(if (keysOpt.isEmpty) 1000 else 5000)
      for (keys <- keysOpt)
        keys.setupClient(socket, ephemeral = true)
      assert(socket.connect(params.heartbeatUri))
      assert(socket.send("ping".getBytes(UTF_8)))
      val resp = socket.recv()
      resp != null && new String(resp, UTF_8) == "ping"
    }
    finally {
      socket.close()
      context.term()
    }
  }

  val tests = Tests {

    test("keys") {
      test("generated") {
        val keys = CurveKeys.generate()
        assert(keys.publicKey.length == 40)
        assert(keys.secretKey.value.length == 40)
        assert(CurveKeys.parse(Some(keys.publicKey), Some(keys.secretKey)) == Right(Some(keys)))
        // our decoder agrees with the JeroMQ one
        for (k <- Seq(keys.publicKey, keys.secretKey.value))
          assert(CurveKeys.z85Decode(k).toOption.get.toSeq == ZMQ.Curve.z85Decode(k).toSeq)
      }
      test("none") {
        assert(CurveKeys.parse(None, None) == Right(None))
      }
      test("only one") {
        val keys = CurveKeys.generate()
        assert(CurveKeys.parse(Some(keys.publicKey), None).isLeft)
        assert(CurveKeys.parse(None, Some(keys.secretKey)).isLeft)
      }
      test("malformed") {
        val keys = CurveKeys.generate()
        def check(pub: String, sec: String) =
          assert(CurveKeys.parse(Some(pub), Some(Secret(sec))).isLeft)
        check(keys.publicKey.drop(1), keys.secretKey.value)
        check(keys.publicKey, keys.secretKey.value + "a")
        check(keys.publicKey.updated(3, '"'), keys.secretKey.value)
        check(keys.publicKey, keys.secretKey.value.updated(3, '\u00e9'))
        // valid characters, but encodes a value larger than 2^32
        check("#####" + keys.publicKey.drop(5), keys.secretKey.value)
        // the secret key isn't printed in error messages
        val malformedSecret = "x" * 39 + "\""
        val err = CurveKeys.parse(Some(keys.publicKey), Some(Secret(malformedSecret)))
          .swap.toOption.get
        assert(!err.contains(malformedSecret))
      }
    }

    test("connection file") {
      val keys   = CurveKeys.generate()
      val params = ConnectionParameters.randomLocal().withCurveKeys(Some(keys))

      val json = new String(writeToArray(JsonConnection.fromParams(params)), UTF_8)
      assert(json.contains(s""""curve_publickey":"${keys.publicKey.replace("\\", "\\\\")}""""))
      assert(json.contains("\"curve_secretkey\":"))
      val readParams = readFromArray(json.getBytes(UTF_8))(JsonConnection.codec)
        .connectionParameters
      assert(readParams.curveKeys == Right(Some(keys)))

      val noKeysJson =
        new String(writeToArray(JsonConnection.fromParams(ConnectionParameters.randomLocal())))
      assert(!noKeysJson.contains("curve_"))

      val registration = Registration(
        kernel_id = "kernel-id",
        transport = "tcp",
        registration_ip = "127.0.0.1",
        registration_port = 1234,
        key = Secret("key"),
        signature_scheme = Some("hmac-sha256"),
        curve_publickey = Some(keys.publicKey),
        curve_secretkey = Some(keys.secretKey)
      )
      val readRegistration =
        readFromArray(writeToArray(registration)(Registration.codec))(Registration.codec)
      assert(readRegistration == registration)
      assert(readRegistration.connectionParameters.curveKeys == Right(Some(keys)))
    }

    test("kernel spec metadata") {
      def metadata(input: Option[String]) =
        new String(Install.withDefaultMetadata(input.map(s => RawJson(s.getBytes(UTF_8)))).value)
      assert(metadata(None) == """{"supported_encryption":["curve"]}""")
      assert(
        metadata(Some("""{"debugger":true}""")) ==
          """{"debugger":true,"supported_encryption":["curve"]}"""
      )
      // values passed explicitly win
      assert(
        metadata(Some("""{"supported_encryption":[]}""")) == """{"supported_encryption":[]}"""
      )
    }

    test("only one key") {
      val keys = CurveKeys.generate()
      for (
        params <- Seq(
          ConnectionParameters.randomLocal().copy(curve_publickey = Some(keys.publicKey)),
          ConnectionParameters.randomLocal().copy(curve_secretkey = Some(keys.secretKey))
        )
      ) {
        val res = connection(params, bind = true, "kernel").attempt.unsafeRunSync()(
          IORuntime.global
        )
        assert(res.left.toOption.exists(_.isInstanceOf[ZeromqConnection.InvalidCurveKeysException]))
      }
    }

    test("encrypted connection") {
      val keys      = CurveKeys.generate()
      val params    = ConnectionParameters.randomLocal().withCurveKeys(Some(keys))
      val ioRuntime = IORuntime.global

      val t =
        for {
          kernel <- connection(params, bind = true, "kernel")
          client <- connection(params, bind = false, "client")
          _      <- kernel.open
          _      <- client.open
          _      <- client.send(Channel.Requests, msg("request"))
          req    <- readOrFail(kernel, Channel.Requests)
          _ = assert(contentOf(req) == "request")
          _   <- kernel.send(Channel.Requests, msg("reply").copy(idents = req.idents))
          rep <- readOrFail(client, Channel.Requests)
          _ = assert(contentOf(rep) == "reply")
          _ = assert(heartbeat(params, Some(keys)))
          _ <- kernel.close(partial = false, lingerDuration = 2.seconds)
          _ <- client.close(partial = false, lingerDuration = 2.seconds)
        } yield ()

      t.unsafeRunSync()(ioRuntime)
    }

    test("clients without the keys get nothing through") {
      val keys      = CurveKeys.generate()
      val params    = ConnectionParameters.randomLocal().withCurveKeys(Some(keys))
      val ioRuntime = IORuntime.global

      // Raw sockets rather than ZeromqConnection-based clients, as sending blocks on sockets
      // whose handshake never completes
      def checkClient(kernel: ZeromqConnection, clientKeysOpt: Option[CurveKeys]): IO[Unit] = {
        val context = ZMQ.context(1)
        val shell   = context.socket(SocketType.DEALER)
        val iopub   = context.socket(SocketType.SUB)
        val run =
          for {
            _ <- IO.blocking {
              for (socket <- Seq(shell, iopub)) {
                socket.setLinger(0)
                for (clientKeys <- clientKeysOpt)
                  clientKeys.setupClient(socket)
              }
              shell.setSendTimeOut(1000)
              iopub.setReceiveTimeOut(2000)
              assert(shell.connect(params.uri(Channel.Requests)))
              assert(iopub.connect(params.uri(Channel.Publish)))
              assert(iopub.subscribe(Array.emptyByteArray))
              shell.sendMore("<IDS|MSG>")
              shell.sendMore("")
              shell.sendMore("{}")
              shell.sendMore("{}")
              shell.sendMore("{}")
              shell.send("{}")
            }
            req <- read(kernel, Channel.Requests, 2.seconds)
            _ = assert(req.isEmpty)
            _         <- kernel.send(Channel.Publish, msg("published"))
            published <- IO.blocking(iopub.recv())
            _ = assert(published == null)
            _ = assert(!heartbeat(params, clientKeysOpt))
          } yield ()
        run.guarantee {
          IO.blocking {
            shell.close()
            iopub.close()
            context.term()
          }
        }
      }

      val t =
        for {
          kernel <- connection(params, bind = true, "kernel")
          _      <- kernel.open
          // no encryption at all
          _ <- checkClient(kernel, None)
          // encryption, but with another server key
          _ <- checkClient(kernel, Some(CurveKeys.generate()))
          // a client with the right keys still gets through
          client <- connection(params, bind = false, "client")
          _      <- client.open
          _      <- client.send(Channel.Requests, msg("request"))
          req    <- readOrFail(kernel, Channel.Requests)
          _ = assert(contentOf(req) == "request")
          _ <- kernel.close(partial = false, lingerDuration = 2.seconds)
          _ <- client.close(partial = false, lingerDuration = 2.seconds)
        } yield ()

      t.timeout(1.minute).unsafeRunSync()(ioRuntime)
    }

    test("hand over ports with SO_REUSEPORT") {
      if (!ReusePort.supported || scala.util.Properties.isWin)
        "SO_REUSEPORT not supported"
      else {
        // like the launcher does: it binds the ports, then the actual kernel binds them again
        val keys      = CurveKeys.generate()
        val params    = ConnectionParameters.randomLocal().withCurveKeys(Some(keys))
        val ioRuntime = IORuntime.global

        val launcherThreads = ZeromqThreads.create("test-launcher").withReusePort(true)
        val kernelThreads   = ZeromqThreads.create("test-kernel").withReusePort(true)

        def bound(threads: ZeromqThreads) =
          params.channels(
            bind = true,
            threads,
            None,
            LoggerContext.nop,
            bindToRandomPorts = false,
            identityOpt = None
          )

        val t =
          for {
            launcher <- bound(launcherThreads)
            _        <- launcher.open
            client   <- connection(params, bind = false, "client")
            _        <- client.open
            _        <- client.send(Channel.Requests, msg("first"))
            first    <- readOrFail(launcher, Channel.Requests)
            _ = assert(contentOf(first) == "first")
            _      <- launcher.close(partial = false, lingerDuration = 0.seconds)
            _      <- IO.blocking(launcherThreads.context.close())
            kernel <- bound(kernelThreads)
            _      <- kernel.open
            // the client re-connects to the kernel, with a new CurveZMQ handshake
            // giving the client some time to re-connect
            _      <- IO.sleep(2.seconds)
            _      <- client.send(Channel.Requests, msg("second"))
            second <- readOrFail(kernel, Channel.Requests)
            _ = assert(contentOf(second) == "second")
            _ <- kernel.close(partial = false, lingerDuration = 2.seconds)
            _ <- client.close(partial = false, lingerDuration = 2.seconds)
          } yield ()

        t.timeout(1.minute).unsafeRunSync()(ioRuntime)
        "done"
      }
    }
  }
}
