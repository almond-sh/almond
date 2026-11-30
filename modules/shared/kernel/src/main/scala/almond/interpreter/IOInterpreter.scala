package almond.interpreter

import almond.interpreter.api.{CommHandler, ExecuteResult, OutputHandler}
import almond.interpreter.input.InputManager
import almond.protocol.{Execute, History, KernelInfo}
import cats.effect.IO
import fs2.concurrent.SignallingRef

trait IOInterpreter {

  def init: IO[Unit] =
    IO.unit

  def execute(
    code: String,
    storeHistory: Boolean,
    inputManager: Option[InputManager],
    outputHandler: Option[OutputHandler],
    messageOpt: Option[Message[Execute.Request]]
  ): IO[ExecuteResult]

  def interruptSupported: Boolean =
    false
  def interrupt: IO[Unit] =
    IO.unit

  def shutdown: IO[Unit]

  /** Answers the requests of the Jupyter debugger protocol, if this kernel supports it */
  def debugger: Option[Debugger] = None

  def supportComm: Boolean                           = false
  def setCommHandler(commHandler: CommHandler): Unit = {}

  def isComplete(code: String): IO[Option[IsCompleteResult]] =
    IO.pure(None)

  def complete(code: String, pos: Int): IO[Completion] =
    IO.pure(Completion.empty(pos))

  final def complete(code: String): IO[Completion] =
    complete(code, code.length)

  def inspect(code: String, pos: Int, detailLevel: Int): IO[Option[Inspection]] =
    IO.pure(None)

  def history(request: History.Request): IO[History.Reply] =
    IO.pure(
      if (request.output) History.Reply.WithOutput(Nil)
      else History.Reply.Simple(Nil)
    )

  def executionCount: IO[Int]

  def kernelInfo: IO[KernelInfo]

  def cancelledSignal: SignallingRef[IO, Boolean]

}
