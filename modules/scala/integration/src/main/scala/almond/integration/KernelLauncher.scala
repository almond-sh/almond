package almond.integration

import almond.channels.zeromq.ZeromqThreads
import almond.channels.{
  Channel,
  Connection,
  ConnectionParameters,
  CurveKeys,
  Message => RawMessage
}
import almond.protocol.{Connection => ConnectionSpec, KernelSpec, Registration}
import almond.testkit.Dsl._
import almond.testkit.{ClientStreams, TestLogging}
import cats.effect.IO
import cats.effect.unsafe.IORuntime
import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReaderException, readFromArray, writeToArray}
import coursier.jvm.{JavaHome, JvmCache}
import fs2.concurrent.SignallingRef
import io.github.alexarchambault.testutil.{TestOutput, TestUtil}
import org.zeromq.{SocketType, ZMQ}

import java.io.{File, IOException}
import java.nio.charset.StandardCharsets
import java.nio.channels.ClosedSelectorException
import java.nio.file.FileSystemException
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.{ConcurrentHashMap, TimeoutException}
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

import scala.annotation.tailrec
import scala.concurrent.{Await, ExecutionContext}
import scala.concurrent.duration.{Duration, DurationInt, FiniteDuration}
import scala.util.control.NonFatal
import scala.util.Properties

object KernelLauncher {

  def enableOutputFrame  = System.getenv("CI") == null
  def enableSilentOutput = true
  def printOutputOnError = true

  lazy val testScalaVersion = sys.props.getOrElse(
    "almond.test.scala-version",
    sys.error("almond.test.scala-version Java property not set")
  )

  lazy val testScala212Version = sys.props.getOrElse(
    "almond.test.scala212-version",
    sys.error("almond.test.scala212-version Java property not set")
  )

  lazy val testScala213Version = sys.props.getOrElse(
    "almond.test.scala213-version",
    sys.error("almond.test.scala213-version Java property not set")
  )

  lazy val testLibraryPropertiesScalaVersion = sys.props.getOrElse(
    "almond.test.library-properties-scala-version",
    sys.error("almond.test.library-properties-scala-version Java property not set")
  )

  lazy val kernelShapelessVersion = sys.props.getOrElse(
    "almond.test.shapeless-version-pulled-by-kernel",
    sys.error("almond.test.shapeless-version-pulled-by-kernel Java property not set")
  )

  lazy val localRepoRoot = sys.props.get("almond.test.local-repo")
    .map(os.Path(_))
    .getOrElse {
      sys.error("almond.test.local-repo Java property not set")
    }

  lazy val almondVersion = sys.props.getOrElse(
    "almond.test.version",
    sys.error("almond.test.version Java property not set")
  )

  lazy val cs = sys.props.getOrElse(
    "almond.test.cs-launcher",
    sys.error("almond.test.cs-launcher Java property not set")
  )

  /** Directory with the app descriptors of the repository, that `cs launch` gets the `almond` app
    * from
    */
  lazy val appChannel = sys.props.get("almond.test.app-channel")
    .map(os.Path(_))
    .getOrElse {
      sys.error("almond.test.app-channel Java property not set")
    }

  /** A JVM to run kernels on
    *
    * @param java
    *   path to its java command
    * @param env
    *   environment variables making it the default JVM of the processes that get them (and of the
    *   processes they start)
    */
  final case class Jvm(java: String, env: Map[String, String])

  private lazy val jvmCache = JvmCache().withDefaultIndex
  private lazy val javaHome = JavaHome().withCache(jvmCache)
  private val jvms          = new ConcurrentHashMap[String, Jvm]

  /** The JVM with the passed coursier id, downloaded to the coursier cache if needed. */
  def jvm(id: String): Jvm =
    jvms.computeIfAbsent(
      id,
      { id =>
        val home = javaHome.get(id).unsafeRun()(jvmCache.archiveCache.cache.ec)
        val java = JavaHome.javaBin(home.toPath, JavaHome.defaultPathExtensions).getOrElse {
          sys.error(s"No java command found in JVM $id under $home")
        }
        val env = javaHome.environmentFor(isSystem = false, home).transientUpdates().toMap
        Jvm(java.toString, env)
      }
    )

  // Where the Ammonite snapshots we depend on live. Spelled as a URL rather than as the
  // central:maven-snapshots alias, as the coursier embedded in the kernels we launch predates
  // that alias, and ignores COURSIER_REPOSITORIES altogether when it can't parse it.
  def mavenSnapshotsRepo = "https://central.sonatype.com/repository/maven-snapshots"

  /** Whether the kernels we launch need the snapshot repository above.
    *
    * Set by the build, which only adds that repository to the modules that actually depend on a
    * snapshot - adding it here when the build didn't would have us hit it for nothing, and hide a
    * kernel that resolves fine from release repositories only.
    */
  lazy val useMavenSnapshots = System.getenv("ALMOND_INTEGRATION_MAVEN_SNAPSHOTS") match {
    case "true"  => true
    case "false" => false
    case null    => sys.error("ALMOND_INTEGRATION_MAVEN_SNAPSHOTS not set")
    case other   => sys.error(s"Unrecognized ALMOND_INTEGRATION_MAVEN_SNAPSHOTS value '$other'")
  }

  /** Repositories the launchers and kernels under test are installed and resolved from
    *
    * The local repository, with the modules we build, comes first. The snapshot versions we build
    * also exist in the Maven snapshot repository (published from the main branch) and possibly in
    * the Ivy2 local one, and coursier takes a snapshot from the first repository that has it -
    * looking at repositories in order, first among what it has in cache (which includes everything
    * from local repositories), then by downloading. So any repository listed before ours would have
    * launchers pick almond modules from there rather than the ones under test, as soon as the
    * coursier cache has them.
    */
  lazy val repositories: Seq[String] = {
    val defaultRepos = sys.env.get("COURSIER_REPOSITORIES")
      .map(_.split('|').toSeq.map(_.trim).filter(_.nonEmpty))
      .filter(_.nonEmpty)
      .getOrElse(Seq("ivy2Local", "central"))
    val snapshotRepos =
      if (useMavenSnapshots && !defaultRepos.contains(mavenSnapshotsRepo)) Seq(mavenSnapshotsRepo)
      else Nil
    localRepoRoot.toNIO.toUri.toASCIIString.stripSuffix("/") +: (defaultRepos ++ snapshotRepos)
  }

  object TmpDir {

    private lazy val baseTmpDir = {
      Option(System.getenv("ALMOND_INTEGRATION_TMP")).getOrElse {
        sys.error("ALMOND_INTEGRATION_TMP not set")
      }
      val base = os.Path(System.getenv("ALMOND_INTEGRATION_TMP"))
      val rng  = new SecureRandom
      val d    = base / s"run-${math.abs(rng.nextInt().toLong)}"
      os.makeDir.all(d)
      Runtime.getRuntime.addShutdownHook(
        new Thread("scala-cli-its-clean-up-tmp-dir") {
          setDaemon(true)
          override def run(): Unit =
            try os.remove.all(d)
            catch {
              case NonFatal(_) =>
                System.err.println(s"Could not remove $d, ignoring it.")
            }
        }
      )
      d
    }

    private val tmpCount = new AtomicInteger

    def withTmpDir[T](f: os.Path => T): T = {
      val tmpDir = baseTmpDir / s"test-${tmpCount.incrementAndGet()}"
      os.makeDir.all(tmpDir)
      val tmpDir0 = os.Path(tmpDir.toIO.getCanonicalFile)
      def removeAll(): Unit =
        try os.remove.all(tmpDir0)
        catch {
          case ex: IOException =>
            System.err.println(s"Ignoring $ex while removing $tmpDir0")
        }
      try f(tmpDir0)
      finally removeAll()
    }

    def tmpDir(): os.Path = {
      val tmpDir = baseTmpDir / s"test-${tmpCount.incrementAndGet()}"
      os.makeDir.all(tmpDir)
      os.Path(tmpDir.toIO.getCanonicalFile)
    }
  }

  sealed abstract class LauncherType extends Product with Serializable {
    def isTwoStepStartup: Boolean
  }
  object LauncherType {
    case object Legacy extends LauncherType {
      def isTwoStepStartup = false
    }
    case object Jvm extends LauncherType {
      def isTwoStepStartup = true
    }
  }

  /** Pseudo registration service, receiving the connection info of kernels started with a
    * registration file (kernel startup handshake)
    */
  private final class RegistrationService(
    key: almond.util.Secret[String],
    curveKeysOpt: Option[CurveKeys]
  ) {
    private val delimiter = "<IDS|MSG>".getBytes(StandardCharsets.UTF_8)
    private val context   = ZMQ.context(1)
    private val socket    = context.socket(SocketType.ROUTER)
    socket.setLinger(1000)
    private val port = socket.bindToRandomPort("tcp://127.0.0.1")

    val registration: Registration =
      Registration(
        kernel_id = UUID.randomUUID().toString,
        transport = "tcp",
        registration_ip = "127.0.0.1",
        registration_port = port,
        key = key,
        signature_scheme = Some("hmac-sha256"),
        curve_publickey = curveKeysOpt.map(_.publicKey),
        curve_secretkey = curveKeysOpt.map(_.secretKey)
      )

    private def hmac(content: Array[Byte]): Array[Byte] = {
      val mac = Mac.getInstance("HmacSHA256")
      mac.init(new SecretKeySpec(key.value.getBytes(StandardCharsets.UTF_8), "HmacSHA256"))
      mac.doFinal(content).map(b => f"$b%02x").mkString.getBytes(StandardCharsets.UTF_8)
    }

    def waitForConnectionInfo(timeout: FiniteDuration): Registration.ConnectionInfo = {
      socket.setReceiveTimeOut(timeout.toMillis.toInt)
      val routingId = socket.recv()
      if (routingId == null)
        throw new TimeoutException(s"No connection info received from kernel after $timeout")
      val frames = {
        val b = Vector.newBuilder[Array[Byte]]
        while (socket.hasReceiveMore)
          b += socket.recv()
        b.result()
      }
      frames match {
        case Seq(delim, signature, content)
            if java.util.Arrays.equals(delim, delimiter) &&
            java.util.Arrays.equals(signature, hmac(content)) =>
          val ack = "ACK".getBytes(StandardCharsets.UTF_8)
          socket.sendMore(routingId)
          socket.sendMore(delimiter)
          socket.sendMore(hmac(ack))
          socket.send(ack)
          val info = readFromArray(content)(Registration.ConnectionInfo.codec)
          assert(
            info.kernel_id == registration.kernel_id,
            s"Unexpected kernel id ${info.kernel_id}"
          )
          info
        case _ =>
          sys.error(s"Malformed or badly signed registration message (${frames.length} frame(s))")
      }
    }

    def close(): Unit = {
      socket.close()
      context.close()
    }
  }

  @tailrec
  private def retryPeriodicallyUntil[T](retryUntil: Long, period: Long)(f: => Option[T]): T = {
    val now = System.currentTimeMillis()
    if (now > retryUntil) throw new TimeoutException
    else
      f match {
        case Some(t) => t
        case None =>
          Thread.sleep(math.min(period, retryUntil - now))
          retryPeriodicallyUntil(retryUntil, period)(f)
      }
  }
}

class KernelLauncher(
  val launcherType: KernelLauncher.LauncherType,
  val defaultScalaVersion: String,
  closeForcibly: Boolean = true
) {

  private lazy val ioRuntime = IORuntime.global

  /** How long after session start should we time out if a session takes too long to run */
  def sessionTimeout: Duration = 3.minutes

  import KernelLauncher._

  def isTwoStepStartup = launcherType.isTwoStepStartup

  /** Coursier id of the JVM the kernels run on - the build picks it, see the integration test
    * module there.
    */
  private lazy val kernelJvmId = {
    val prop =
      if (isTwoStepStartup) "almond.test.two-step-startup-jvm"
      else s"almond.test.jvm.$defaultScalaVersion"
    sys.props.getOrElse(prop, sys.error(s"$prop Java property not set"))
  }
  private lazy val defaultKernelJvm = jvm(kernelJvmId)

  /** Major Java version the kernels run on: the build passes these as JVM ids. */
  def kernelJavaMajorVersion: Int = kernelJvmId.toInt

  def kernelBindToRandomPorts: Boolean = true

  /** Whether to pass a registration file rather than a connection file to the kernel (kernel
    * startup handshake), and get the kernel ports via a pseudo registration service
    */
  def kernelUseRegistrationFile: Boolean = false

  /** Whether to pass CurveZMQ keys to the kernel (transport encryption, JEP 145), and use them to
    * connect to it
    */
  def kernelUseCurveEncryption: Boolean = false

  /** Whether to generate a standalone launcher, embedding all the kernel JARs, rather than one
    * pointing at the coursier cache. Only applies to the [[KernelLauncher.LauncherType.Legacy]]
    * launchers: with a two-step startup, the launcher generates the kernel launcher itself.
    */
  def standaloneLauncher: Boolean = false

  /** Whether kernels are installed with a standalone launcher generated beforehand, rather than
    * with `cs launch`
    */
  private def useStandaloneLauncher = standaloneLauncher && !isTwoStepStartup

  /** Repositories passed to `cs`, in place of its default ones, so that ours comes first */
  private def csRepositoryArgs: Seq[String] =
    "--no-default" +: repositories.flatMap(repo => Seq("-r", repo))

  /** What `cs launch` runs to install kernels, along with its options, like the installation pages
    * of the documentation say to
    */
  private def csLaunchApp: Seq[String] =
    if (isTwoStepStartup)
      Seq(s"sh.almond::launcher:$almondVersion")
    else
      // The app descriptor of the repository rather than the one of the coursier apps channel,
      // so that changes to it are tested too
      Seq(
        s"almond:$almondVersion",
        "--scala",
        defaultScalaVersion,
        "--channel",
        appChannel.toString,
        "--default-channels=false",
        "--file-channels=false"
      )

  /** Generates a standalone launcher, the way the documentation says to (see
    * docs/pages/install-other.md)
    */
  private def generateLauncher(output: TestOutput, extraOptions: Seq[String] = Nil): os.Path = {
    val perms: os.PermSet = if (Properties.isWin) null else "rwx------"
    val tmpDir            = os.temp.dir(prefix = "almond-tests", perms = perms)
    val (jarDest, extraOpts) =
      if (Properties.isWin)
        (tmpDir / "launcher", Seq("--bat"))
      else {
        val launcher = tmpDir / "launcher.jar"
        (launcher, Nil)
      }
    val res = os.proc(
      cs,
      "bootstrap",
      "--standalone",
      csRepositoryArgs,
      "-o",
      jarDest,
      csLaunchApp,
      extraOpts,
      extraOptions
    )
      .call(
        stdin = os.Inherit,
        stdout = output.processOutput,
        stderr = output.processOutput,
        check = false
      )
    if (res.exitCode != 0)
      sys.error(
        s"""Error generating an Almond $almondVersion launcher for Scala $defaultScalaVersion
           |
           |If that error is unexpected, you might want to:
           |- remove cached version computation in the build:
           |    find out -name "*publishVersion*" -print0 | xargs -0 rm -f
           |
           |Then try again.
           |""".stripMargin
      )
    jarDest
  }

  private var jarLauncher0: os.Path = null
  private def jarLauncher(output: TestOutput) = {
    if (jarLauncher0 == null)
      synchronized {
        if (jarLauncher0 == null)
          jarLauncher0 = generateLauncher(output)
      }

    jarLauncher0
  }

  @volatile private var threads = ZeromqThreads.create("almond-tests")
  private val threadsLock       = new Object

  // not sure why, closing the context right after running a test on Windows
  // creates a deadlock (on the CI, at least)
  private def perTestZeroMqContext = !Properties.isWin

  // Recreate the shared ZeroMQ executors after a close failure. Even when each test gets its own
  // ZeroMQ context (perTestZeroMqContext), the polling / open-close thread pools are shared and
  // single-threaded, so a close that timed out leaves the operation stuck on them - every later
  // test then queues up behind that stuck thread and fails with "Timeout when opening ZeroMQ
  // connections". Swapping in fresh pools lets the following tests make progress, and abandons the
  // stuck ones rather than letting one hung close take down the whole suite.
  private def replaceSharedZeromqThreadsAfterCloseFailure(
    failedThreads: ZeromqThreads,
    output: TestOutput,
    cause: Throwable
  ): Unit =
    threadsLock.synchronized {
      if (threads eq failedThreads) {
        threads = ZeromqThreads.create("almond-tests")
        output.printStream.println(
          "Recreated shared ZeroMQ context and threads after close failure"
        )
        cause.printStackTrace(output.printStream)
        failedThreads.closePools()
      }
      else
        output.printStream.println(
          s"Shared ZeroMQ context and threads were already recreated after close failure: $cause"
        )
    }

  private def stackTracePrinterThread(output: TestOutput): Thread =
    new Thread("stack-trace-printer") {
      import scala.jdk.CollectionConverters._
      setDaemon(true)
      override def run(): Unit =
        try {
          output.printStream.println("stack-trace-printer thread starting")
          while (true) {
            Thread.sleep(1.minute.toMillis)
            Thread.getAllStackTraces
              .asScala
              .toMap
              .toVector
              .sortBy(_._1.getId)
              .foreach {
                case (t, stack) =>
                  output.printStream.println(s"Thread $t (${t.getState}, ${t.getId})")
                  for (e <- stack)
                    output.printStream.println(s"  $e")
                  output.printStream.println()
              }
          }
        }
        catch {
          case _: InterruptedException =>
            output.printStream.println("stack-trace-printer thread interrupted")
        }
        finally
          output.printStream.println("stack-trace-printer thread exiting")
    }

  // Terminate a per-test ZeroMQ context on a dedicated thread, with a hard deadline. Terminating a
  // context is a blocking native call that can hang if a socket is still busy, so we never run it on
  // the test thread directly: if it doesn't return in time we abandon it rather than deadlocking the
  // test run. When we already hit a connection close failure, a stuck termination is expected, so we
  // just log it; otherwise it's unexpected and treated as an error.
  private def closeTestContext(
    ctx: ZMQ.Context,
    output: TestOutput,
    abandonOnTimeout: Boolean
  ): Unit = {
    val printer = stackTracePrinterThread(output)
    val closer =
      new Thread("close-test-zeromq-context") {
        setDaemon(true)
        override def run(): Unit = ctx.close()
      }
    try {
      printer.start()
      output.printStream.println("Closing test ZeroMQ context")
      closer.start()
      closer.join(2.minutes.toMillis)
      if (closer.isAlive)
        if (abandonOnTimeout)
          output.printStream.println(
            "Timeout when closing test ZeroMQ context after a connection close failure, abandoning it"
          )
        else
          sys.error("Timeout when closing ZeroMQ context")
      else
        output.printStream.println("Test ZeroMQ context closed")
    }
    finally
      printer.interrupt()
  }

  def session(
    conn: Connection,
    ctx: ZMQ.Context,
    zeromqThreads: ZeromqThreads,
    output: TestOutput,
    ioRuntime: IORuntime,
    sendInterruptSignal0: () => Unit
  ): Session with AutoCloseable =
    new Session with AutoCloseable {
      def helperIORuntime = ioRuntime
      override def sendInterruptSignal(): Unit =
        sendInterruptSignal0()
      def run(streams: ClientStreams): Unit =
        run(streams, 1.minute)
      override def run(streams: ClientStreams, timeout: FiniteDuration): Unit = {

        val s = SignallingRef[IO, Boolean](false).unsafeRunSync()(ioRuntime)

        val t = for {
          fib1 <- conn.sink(streams.source).compile.drain.start
          // Interrupting that stream waits for the ongoing poll of each channel to time out, so we
          // poll with a short delay - with the default one (1 second), each cell would take an extra
          // second to run
          fib2 <- streams.sink(conn.stream(pollingDelay = 10.millis).interruptWhen(s))
            .compile.drain.start
          _ <- fib1.join.attempt.flatMap {
            case Left(e)  => IO.raiseError(new Exception(e))
            case Right(r) => IO.pure(r)
          }
          _ <- s.set(true)
          _ <- fib2.join.attempt.flatMap {
            case Left(e: ClosedSelectorException) => IO.pure(())
            case Left(e)                          => IO.raiseError(new Exception(e))
            case Right(r)                         => IO.pure(r)
          }
        } yield ()

        try Await.result(t.unsafeToFuture()(ioRuntime), timeout)
        catch {
          case NonFatal(e) => throw new Exception(e)
        }
      }

      def close(): Unit = {
        val connCloseError =
          try {
            conn.close(partial = false, lingerDuration = Duration.Zero)
              .unsafeRunTimed(2.minutes)(ioRuntime)
              .getOrElse {
                sys.error("Timeout when closing ZeroMQ connections")
              }
            None
          }
          catch {
            case NonFatal(e) =>
              replaceSharedZeromqThreadsAfterCloseFailure(zeromqThreads, output, e)
              Some(e)
          }

        // Always reclaim the per-test ZeroMQ context, even when closing the connection above failed
        // or timed out - otherwise its native IO threads and file descriptors leak, and on a busy CI
        // runner that snowballs into the following tests failing to open connections.
        if (perTestZeroMqContext)
          closeTestContext(ctx, output, abandonOnTimeout = connCloseError.isDefined)

        connCloseError.foreach(throw _)
      }
    }

  private def runner(output0: TestOutput, kernelJvm: Jvm): Runner with AutoCloseable =
    new Runner with AutoCloseable {

      def output: Option[TestOutput] = Some(output0)

      override def differedStartUp = isTwoStepStartup

      var proc: os.SubProcess = null
      var sessions            = List.empty[Session with AutoCloseable]
      var jupyterDirs         = List.empty[os.Path]

      private def setupJupyterDir[T](
        options: Seq[String],
        launcherOptions: Seq[String],
        extraClassPath: Seq[String],
        output: TestOutput
      ): (os.Path => os.Shellable, Map[String, String]) = {

        val kernelId = "almond-it"

        val baseCmd: os.Shellable =
          if (useStandaloneLauncher) {
            val jarLauncher0 =
              if (launcherOptions.isEmpty)
                jarLauncher(output)
              else
                generateLauncher(output, launcherOptions)
            val baseCp = (extraClassPath :+ jarLauncher0.toString)
              .filter(_.nonEmpty)
              .mkString(File.pathSeparator)
            Seq[os.Shellable](
              kernelJvm.java,
              "-Xmx1g",
              "-cp",
              baseCp,
              // standalone launchers have a main class of their own, that reads the JARs they embed
              "coursier.bootstrap.launcher.ResourcesLauncher"
            )
          }
          else {
            // Installing the kernel like the documentation says to, with a command like
            // cs launch --use-bootstrap almond:… -- --install
            // The extra class path only matters to the kernel, that gets it from
            // --extra-startup-class-path below. The launcher options are options of the almond
            // launcher with a two-step startup (passed below), and cs options else.
            val csLaunchOptions = if (isTwoStepStartup) Nil else launcherOptions
            Seq[os.Shellable](
              cs,
              "launch",
              "--use-bootstrap",
              csLaunchApp,
              csRepositoryArgs,
              csLaunchOptions,
              "--"
            )
          }

        val extraStartupClassPathOpts =
          extraClassPath.flatMap(elem => Seq("--extra-startup-class-path", elem))

        val twoStepStartupOpts =
          if (isTwoStepStartup)
            launcherOptions ++
              Seq("--scala", defaultScalaVersion)
          else
            Nil

        val dir = TmpDir.tmpDir()
        jupyterDirs = dir :: jupyterDirs
        val proc0 = os.proc(
          baseCmd,
          "--log",
          "debug",
          "--color=false",
          "--install",
          "--jupyter-path",
          dir,
          "--id",
          kernelId,
          extraStartupClassPathOpts,
          twoStepStartupOpts,
          options
        )
        proc0.call(
          env = kernelJvm.env,
          stdin = os.Inherit,
          stdout = output.processOutput,
          stderr = output.processOutput
        )

        val specFile = dir / kernelId / "kernel.json"
        val spec     = readFromArray(os.read.bytes(specFile))(KernelSpec.codec)

        // The kernel spec runs the JVM it was installed with, kernelJvm, and points JAVA_HOME
        // at it
        assert(
          spec.argv.headOption.exists { cmd =>
            cmd == kernelJvm.java ||
            java.nio.file.Files.isSameFile(
              java.nio.file.Paths.get(cmd),
              java.nio.file.Paths.get(kernelJvm.java)
            )
          },
          s"Unexpected kernel command: ${spec.argv.mkString(" ")}"
        )
        val f: os.Path => os.Shellable =
          connFile =>
            spec.argv.map {
              case "{connection_file}" => connFile: os.Shellable
              case arg                 => arg: os.Shellable
            }
        (f, kernelJvm.env ++ spec.env.map)
      }

      def withSession[T](options: String*)(f: Session => T)(implicit sessionId: SessionId): T =
        withRunnerSession(options, Nil, Nil)(f)
      def withExtraClassPathSession[T](extraClassPath: String*)(options: String*)(f: Session => T)(
        implicit sessionId: SessionId
      ): T =
        withRunnerSession(options, Nil, extraClassPath)(f)
      def withLauncherOptionsSession[T](launcherOptions: String*)(options: String*)(
        f: Session => T
      )(implicit sessionId: SessionId): T =
        withRunnerSession(options, launcherOptions, Nil)(f)

      def withRunnerSession[T](
        options: Seq[String],
        launcherOptions: Seq[String],
        extraClassPath: Seq[String]
      )(f: Session => T)(implicit sessionId: SessionId): T =
        TestUtil.runWithTimeout(Some(sessionTimeout).collect { case f: FiniteDuration => f }) {
          implicit val sess = runnerSession(options, launcherOptions, extraClassPath, output0)
          var running       = true

          val currentThread = Thread.currentThread()

          val t: Thread =
            new Thread("watch-kernel-proc") {
              setDaemon(true)
              override def run(): Unit = {
                var done = false
                while (running && !done)
                  done = proc.waitFor(100L)
                if (running && done) {
                  val retCode = proc.exitCode()
                  output0.printStream.println(
                    s"Kernel process exited with code $retCode, interrupting test"
                  )
                  currentThread.interrupt()
                }
              }
            }

          t.start()
          try {
            val t0 = f(sess)
            if (Properties.isWin)
              // On Windows, exit the kernel manually from the inside, so that all involved processes
              // exit cleanly. A call to Process#destroy would only destroy the first kernel process,
              // not any of its sub-processes (which would stay around, and such processes would end up
              // filling up memory on Windows).
              exit()
            t0
          }
          finally {
            running = false
            close(Some(output0))
          }
        }

      private def runnerSession(
        options: Seq[String],
        launcherOptions: Seq[String],
        extraClassPath: Seq[String],
        output: TestOutput
      ): Session = {

        close(Some(output))

        val dir      = TmpDir.tmpDir()
        val connFile = dir / "connection.json"

        val params = {
          val params0 =
            if (kernelBindToRandomPorts || kernelUseRegistrationFile)
              ConnectionParameters.randomZeroPorts()
            else ConnectionParameters.randomLocal()
          params0.withCurveKeys(if (kernelUseCurveEncryption) Some(CurveKeys.generate()) else None)
        }

        val registrationServiceOpt =
          if (kernelUseRegistrationFile) {
            val registrationService = new RegistrationService(
              params.key,
              params.curveKeys.fold(err => sys.error(err), identity)
            )
            os.write(connFile, writeToArray(registrationService.registration)(Registration.codec))
            Some(registrationService)
          }
          else {
            os.write(connFile, writeToArray(ConnectionSpec.fromParams(params)))
            None
          }
        val initialConnFileLastModified = os.mtime(connFile)
        if (kernelBindToRandomPorts)
          // just in case, to be sure the the mtime is newer when the kernel
          // updates the connection file
          Thread.sleep(2L)

        val (command, specExtraEnv) = {
          val (f, env0) = setupJupyterDir(options, launcherOptions, extraClassPath, output)
          (f(connFile), env0)
        }

        output.printStream.println(s"Running ${command.value.mkString(" ")}")
        val extraEnv = Map("COURSIER_REPOSITORIES" -> repositories.mkString("|"))

        assert(proc == null)
        proc = os.proc(command).spawn(
          cwd = dir,
          env = extraEnv ++ specExtraEnv,
          stdin = os.Inherit,
          stdout = output.processOutput,
          stderr = output.processOutput
        )

        val zeromqThreads = threads
        val ctx =
          if (perTestZeroMqContext) ZMQ.context(4)
          else zeromqThreads.context

        val conn = {
          def paramsFromConnectionFile: ConnectionParameters =
            if (kernelBindToRandomPorts)
              retryPeriodicallyUntil(
                System.currentTimeMillis() + 2.minutes.toMillis,
                50.millis.toMillis
              ) {
                val connFileLastModified = os.mtime(connFile)
                // The kernel might still be writing the file when its mtime changes, so we wait for
                // it to be readable
                if (connFileLastModified > initialConnFileLastModified)
                  try Some(readFromArray(os.read.bytes(connFile))(ConnectionSpec.codec))
                  catch {
                    case _: JsonReaderException => None
                  }
                else None
              }.connectionParameters
            else {
              if (System.getenv("CI") != null) {
                val delay = 4.seconds
                output.printStream.println(s"Waiting $delay for the kernel to start")
                Thread.sleep(delay.toMillis)
                output.printStream.println("Done waiting")
              }
              params
            }
          val updatedParams =
            registrationServiceOpt match {
              case Some(registrationService) =>
                try {
                  val info = registrationService.waitForConnectionInfo(2.minutes)
                  params.copy(
                    ip = "127.0.0.1",
                    stdin_port = info.stdin_port.toInt,
                    control_port = info.control_port.toInt,
                    hb_port = info.hb_port.toInt,
                    shell_port = info.shell_port.toInt,
                    iopub_port = info.iopub_port.toInt
                  )
                }
                finally registrationService.close()
              case None =>
                paramsFromConnectionFile
            }

          val delay =
            if (kernelBindToRandomPorts || kernelUseRegistrationFile)
              // we already waited for the connection file to be updated, the kernel should already be
              // listening for connections at that time - but allow a generous margin, as a cold
              // kernel JVM handshake can be slow on busy / noisy CI runners
              45.seconds
            else
              2.minutes
          val conn0 = updatedParams
            .channels(
              bind = false,
              ZeromqThreads(zeromqThreads.channelEces, zeromqThreads.selectorOpenCloseEces, ctx),
              lingerPeriod = Some(Duration.Inf),
              logCtx = TestLogging.logCtxForOutput(output),
              identityOpt = Some(UUID.randomUUID().toString),
              bindToRandomPorts = false
            )
            .unsafeRunTimed(delay)(ioRuntime)
            .getOrElse {
              sys.error("Timeout when creating ZeroMQ connections")
            }

          conn0.open.unsafeRunTimed(delay)(ioRuntime).getOrElse {
            sys.error("Timeout when opening ZeroMQ connections")
          }

          conn0
        }

        val sess = session(
          conn,
          ctx,
          zeromqThreads,
          output,
          ioRuntime,
          () => {
            assert(!Properties.isWin, "Interrupt signals not supported on Windows")
            os.proc("kill", "-INT", proc.wrapped.pid().toString).call(stdin = os.Inherit)
          }
        )
        sessions = sess :: sessions
        sess
      }

      def close(): Unit =
        close(None)
      def close(output: Option[TestOutput]): Unit = {
        val ps = output match {
          case Some(output0) => output0.printStream
          case None          => System.err
        }
        // Close every session but don't let a failing one short-circuit the kernel process / temp
        // dir cleanup below - a leaked kernel JVM keeps consuming CPU and memory and drags down the
        // following tests. We surface the first session close error after everything is reaped.
        var sessionCloseError = Option.empty[Throwable]
        sessions.foreach { sess =>
          try sess.close()
          catch {
            case NonFatal(e) =>
              if (sessionCloseError.isEmpty) sessionCloseError = Some(e)
          }
        }
        sessions = Nil
        jupyterDirs.foreach { dir =>
          try os.remove.all(dir)
          catch {
            case e: FileSystemException if Properties.isWin =>
              ps.println(s"Ignoring $e while trying to remove $dir")
          }
        }
        jupyterDirs = Nil
        if (proc != null) {
          if (closeForcibly) {
            proc.close()
            if (proc.isAlive()) {
              if (!proc.waitFor(3.seconds.toMillis)) {
                ps.println(
                  "Test kernel still running, destroying it forcibly"
                )
                proc.destroyForcibly()
              }
            }
            else
              ps.println("Kernel already exited")
          }
          else if (proc.isAlive()) {
            ps.println("Waiting for kernel to exit")
            proc.waitFor(Long.MaxValue)
          }
          else
            ps.println("Kernel already exited")
          proc = null
        }
        sessionCloseError.foreach(throw _)
      }
    }

  def withKernel[T](f: Runner => T)(implicit forceVerbose: AlmondFunSuite.ForceVerbose): T =
    withKernel0(defaultKernelJvm)(f)

  /** Like [[withKernel]], with kernels running on a JVM of major version `minJavaVersion` or later:
    * the one they run on by default if it's recent enough, or one of that version otherwise
    */
  def withKernelOnJava[T](minJavaVersion: Int)(f: Runner => T)(implicit
    forceVerbose: AlmondFunSuite.ForceVerbose
  ): T = {
    val jvm0 =
      if (kernelJavaMajorVersion >= minJavaVersion) defaultKernelJvm
      else jvm(minJavaVersion.toString)
    withKernel0(jvm0)(f)
  }

  private def withKernel0[T](kernelJvm: Jvm)(f: Runner => T)(implicit
    forceVerbose: AlmondFunSuite.ForceVerbose
  ): T = {

    var runner0: Runner with AutoCloseable = null

    val output = new TestOutput(
      enableOutputFrame = !forceVerbose.force && enableOutputFrame,
      enableSilentOutput = !forceVerbose.force && enableSilentOutput
    )

    var success = false
    try {
      output.start()
      runner0 = runner(output, kernelJvm)
      val res = f(runner0)
      success = true
      res
    }
    finally {
      if (runner0 != null)
        runner0.close()
      output.close(success = success, printOutputOnError = printOutputOnError)
    }
  }

}
