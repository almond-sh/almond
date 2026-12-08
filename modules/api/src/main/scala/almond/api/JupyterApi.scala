package almond.api

import almond.interpreter.api.{CommHandler, DisplayData, ExecuteResult, OutputHandler}
import jupyter.{Displayer, Displayers}

import java.io.{OutputStream, PrintStream}
import java.util.concurrent.atomic.AtomicInteger
import java.util.{Locale, UUID}

import scala.reflect.{ClassTag, classTag}

abstract class JupyterApi { api =>

  import JupyterApi.{CompletionHook, ExceptionHandler, ExecuteHook, ExecuteRequest, InspectionHook}

  /** Request input from the the Jupyter UI */
  final def stdin(prompt: String = "", password: Boolean = false): String =
    stdinOpt(prompt, password).getOrElse {
      throw new Exception("stdin not available")
    }

  def stdinOpt(prompt: String = "", password: Boolean = false): Option[String]

  def silent(s: Boolean): Unit = {}
  def silent: Boolean          = false

  protected implicit def changingPublish: OutputHandler =
    new almond.interpreter.api.OutputHandler.OnlyUpdateVia(commHandlerOpt)

  /** Jupyter publishing helper
    *
    * Allows to push display items to the front-end.
    */
  final implicit lazy val publish: OutputHandler =
    new OutputHandler.StableOutputHandler(changingPublish)

  def commHandlerOpt: Option[CommHandler] =
    None
  final implicit def commHandler: CommHandler =
    commHandlerOpt.getOrElse {
      throw new Exception("Comm handler not available (not supported)")
    }
  final def comm: CommHandler = commHandler

  protected def updatableResults0: JupyterApi.UpdatableResults

  final lazy val updatableResults: JupyterApi.UpdatableResults =
    updatableResults0

  def register[T: ClassTag](f: T => Map[String, String]): Unit =
    Displayers.register(
      classTag[T].runtimeClass.asInstanceOf[Class[T]],
      new Displayer[T] {
        import scala.collection.JavaConverters._
        def display(t: T) = f(t).asJava
      }
    )

  /** Add a hook that can preprocess cell code right before it's executed
    *
    * @param hook
    *   the hook to add
    * @return
    *   true if the hook was freshly added, false it was already added before this call
    */
  def addExecuteHook(hook: ExecuteHook): Boolean

  /** Remove a hook that can preprocess cell code right before it's executed
    *
    * @param hook
    *   the hook to remove
    * @return
    *   true if the hook was removed, false it wasn't found in the current hook list
    */
  def removeExecuteHook(hook: ExecuteHook): Boolean

  /** Add a hook that runs after each cell, and can alter the cell's result
    *
    * @param hook
    *   the hook to add
    * @return
    *   true if the hook was freshly added, false it was already added before this call
    */
  def addPostRunHook(hook: JupyterApi.PostRunHook): Boolean

  /** Remove a hook that runs after each cell, and can alter the cell's result
    *
    * @param hook
    *   the hook to remove
    * @return
    *   true if the hook was removed, false it wasn't found in the current hook list
    */
  def removePostRunHook(hook: JupyterApi.PostRunHook): Boolean

  /** List of hooks to run after each cell that can alter the cell's result */
  def postRunHooks(): Seq[JupyterApi.PostRunHook]

  /** Add a hook that can complete code, rather than the Scala compiler
    *
    * Use it for cells whose code isn't Scala, like the ones of a custom cell magic handled by an
    * execute hook.
    *
    * @param hook
    *   the hook to add
    * @return
    *   true if the hook was freshly added, false it was already added before this call
    */
  def addCompletionHook(hook: CompletionHook): Boolean

  /** Remove a hook that can complete code
    *
    * @param hook
    *   the hook to remove
    * @return
    *   true if the hook was removed, false it wasn't found in the current hook list
    */
  def removeCompletionHook(hook: CompletionHook): Boolean

  /** List of hooks that can complete code, in the order they're tried */
  def completionHooks(): Seq[CompletionHook]

  /** Add a hook that can inspect code (show details about what's under the cursor), rather than the
    * Scala compiler
    *
    * @param hook
    *   the hook to add
    * @return
    *   true if the hook was freshly added, false it was already added before this call
    */
  def addInspectionHook(hook: InspectionHook): Boolean

  /** Remove a hook that can inspect code
    *
    * @param hook
    *   the hook to remove
    * @return
    *   true if the hook was removed, false it wasn't found in the current hook list
    */
  def removeInspectionHook(hook: InspectionHook): Boolean

  /** List of hooks that can inspect code, in the order they're tried */
  def inspectionHooks(): Seq[InspectionHook]

  /** Add a hook to be run right after a cell is interrupted
    *
    * These hooks are those of the Ammonite interpreter (`interp.addPostInterruptHook`, …): hooks
    * added via either API are run, listed, and can be removed, via both.
    *
    * @param name
    *   name to identify the hook (see `removePostInterruptHook`)
    * @param hook
    *   the hook to add
    * @return
    *   true if the hook was freshly added, false it was already added before this call
    */
  def addPostInterruptHook(name: String, hook: () => Unit): Boolean

  /** Remove a hook to be run right after a cell is interrupted
    *
    * @param name
    *   name that identifies the hook (see `addPostInterruptHook`)
    * @return
    *   true if the hook was removed, false it wasn't found in the current hook list
    */
  def removePostInterruptHook(name: String): Boolean

  /** List of hooks to be run right after a cell is interrupted */
  def postInterruptHooks(): Seq[(String, () => Unit)]

  /** Runs hooks meant to be run right after a cell is interrupted */
  def runPostInterruptHooks(): Unit

  /** Registers an exception handler, that can process exceptions thrown by user code
    *
    * @param handler
    *   the `ExceptionHandler` to register
    * @return
    *   true if the handler was freshly registered, false it was already registered before this call
    */
  def addExceptionHandler(handler: ExceptionHandler): Boolean

  /** Unregisters an exception handler
    *
    * @param handler
    *   the `ExceptionHandler` to unregister
    * @return
    *   true if the handler was unregistered, false it wasn't found in the current handler list
    */
  def removeExceptionHandler(handler: ExceptionHandler): Boolean

  /** List of exception handlers that should process exceptions thrown in user code */
  def exceptionHandlers(): Seq[ExceptionHandler]

  /** Helper to add simple exception handlers
    *
    * Match on the exception class or classes you'd like to handle, like
    * {{{
    *   kernel.handleExceptions {
    *     case ex: MyException => // ...
    *     case other: OtherException if other.thing == 2 => // ...
    *   }
    * }}}
    *
    * These handlers don't modify the exception class. The original exception will still be reported
    * to users.
    *
    * @param pf
    *   partial function defined for exceptions you'd like to handle
    */
  final def handleExceptions(pf: PartialFunction[Throwable, Unit]): Unit =
    addExceptionHandler { ex =>
      if (pf.isDefinedAt(ex))
        pf(ex)
      Some(ex)
    }

  def consoleOut: PrintStream
  def consoleErr: PrintStream

  /** Changes where the kernel's own console output goes
    *
    * That's the output of `consoleOut` and `consoleErr`, the kernel logs, and the cell output that
    * the kernel mirrors to the console when it runs with `--quiet=false`. These are initially
    * written to the kernel's file descriptors 1 and 2. Code that points these file descriptors at
    * something else, to capture the output of native code, can call this to keep the kernel's own
    * output out of what it captures.
    *
    * @param out
    *   where to send the kernel's console standard output
    * @param err
    *   where to send the kernel's console standard error (logs, …)
    * @return
    *   whether the console output could be redirected (it can't if the kernel didn't set up
    *   redirectable console streams when it started, when embedded in tests, say)
    */
  def redirectConsole(out: OutputStream, err: OutputStream): Boolean

  /** Sends the kernel's own console output to its initial destination again (see `redirectConsole`)
    */
  def resetConsole(): Unit

  /** Details about the current execute request, if any */
  def currentExecuteRequest(): Option[ExecuteRequest]
}

object JupyterApi {

  /** A hook, that can pre-process code right before it's executed
    */
  @FunctionalInterface
  abstract class ExecuteHook {

    /** Pre-processes code right before it's executed.
      *
      * Like when actual code is executed, `println` / `{Console,System}.{out,err}` get sent to the
      * cell output, stdin can be requested from users, CommHandler and OutputHandler can be used,
      * etc.
      *
      * When several hooks were added, they are called in the order they were added. The output of
      * the previous hook gets passed to the next one, as long as hooks return code to be executed
      * rather than an `ExecuteHookResult`.
      *
      * @param code
      *   Code to be pre-processed
      * @return
      *   Either code to be executed (right), or an `ExecuteHookResult` (left)
      */
    def hook(code: String): Either[ExecuteHookResult, String]
  }

  /** A hook, that can be run after each cell and can alter the cell's result */
  @FunctionalInterface
  abstract class PostRunHook {

    /** Processes a cell's result
      *
      * @param result
      *   the input cell result
      * @return
      *   the cell result, can be a new one or the input one as is
      */
    def process(result: ExecuteResult): ExecuteResult
  }

  /** A hook, that can complete code instead of the Scala compiler
    *
    * Unlike execute hooks, completion hooks are called from threads other than the one running
    * cells, possibly while a cell is running. Implementations must be thread-safe.
    */
  @FunctionalInterface
  abstract class CompletionHook {

    /** Completes code
      *
      * Hooks are tried in the order they were added. The first one returning a result wins. If none
      * does, the code is completed as Scala code.
      *
      * @param code
      *   the whole code of the cell, as is (cell magics included)
      * @param pos
      *   position of the cursor in `code`, as a `String` (UTF-16 char) index
      * @return
      *   `None` to let the next hooks or the Scala compiler complete the code, or the completions,
      *   possibly empty
      */
    def complete(code: String, pos: Int): Option[CompletionHookResult]
  }

  /** Completions returned by a [[CompletionHook]]
    *
    * @param from
    *   start of the text that a match replaces, as a `String` index in the cell code
    * @param until
    *   end (exclusive) of the text that a match replaces, as a `String` index in the cell code
    * @param matches
    *   possible replacements of the text between `from` and `until`
    * @param types
    *   if not empty, the kind of each match ("function", "class", "module", …), aligned with
    *   `matches` (ignored if it doesn't have as many elements as `matches`)
    */
  final case class CompletionHookResult(
    from: Int,
    until: Int,
    matches: Seq[String],
    types: Seq[String] = Nil
  )

  /** A hook, that can inspect code instead of the Scala compiler
    *
    * Like completion hooks, inspection hooks are called from threads other than the one running
    * cells, possibly while a cell is running. Implementations must be thread-safe.
    */
  @FunctionalInterface
  abstract class InspectionHook {

    /** Inspects code, typically to show details about the identifier under the cursor
      *
      * Hooks are tried in the order they were added. The first one returning a result wins. If none
      * does, the code is inspected as Scala code.
      *
      * @param code
      *   the whole code of the cell, as is (cell magics included)
      * @param pos
      *   position of the cursor in `code`, as a `String` (UTF-16 char) index
      * @param detailLevel
      *   0 for `obj?`-like inspections, 1 for `obj??`-like ones (more details, like sources)
      * @return
      *   `None` to let the next hooks or the Scala compiler inspect the code, or what to show
      */
    def inspect(code: String, pos: Int, detailLevel: Int): Option[InspectionHookResult]
  }

  /** Inspection returned by an [[InspectionHook]]
    *
    * @param data
    *   what to show, or `None` if there's nothing to show (no Scala inspection is attempted then)
    */
  final case class InspectionHookResult(data: Option[DisplayData])

  /** Can be returned by `ExecuteHook.hook` to stop code execution.
    */
  sealed abstract class ExecuteHookResult extends Product with Serializable
  object ExecuteHookResult {

    /** Returns data to be displayed */
    final case class Success(data: DisplayData = DisplayData.empty) extends ExecuteHookResult

    /** Exception-like error
      *
      * If you'd like to build one out of an actual `Throwable`, just throw it. It will then be
      * caught while the hook is running, and sent to users.
      */
    final case class Error(
      name: String,
      message: String,
      stackTrace: List[String]
    ) extends ExecuteHookResult

    /** Tells the front-end that execution was aborted */
    case object Abort extends ExecuteHookResult

    /** Should instruct the front-end to prompt the user for exit */
    case object Exit extends ExecuteHookResult
  }

  private lazy val useRandomIds: Boolean =
    Option(System.getenv("ALMOND_USE_RANDOM_IDS"))
      .orElse(sys.props.get("almond.ids.random"))
      .forall(s => s == "1" || s.toLowerCase(Locale.ROOT) == "true")

  private val updatableIdCounter = new AtomicInteger(1111111)

  abstract class UpdatableResults {

    @deprecated("Use updatable instead", "0.4.1")
    def addVariable(k: String, v: String): Unit =
      updatable(k, v)
    @deprecated("Use update instead", "0.4.1")
    def updateVariable(k: String, v: String, last: Boolean): Unit =
      update(k, v, last)

    def updatable(k: String, v: String): Unit = {
      // temporary dummy implementation for binary compatibility
    }
    def updatable(v: String): String = {
      val id =
        if (useRandomIds)
          UUID.randomUUID().toString
        else
          updatableIdCounter.incrementAndGet().toString
      updatable(id, v)
      id
    }
    def update(k: String, v: String, last: Boolean): Unit = {
      // temporary dummy implementation for binary compatibility
    }

    /** Same as `update`, but only computes the new value when the update is actually sent
      *
      * Updates can be coalesced (if several updates are made for the same key in a short amount of
      * time, only the latest one is sent). In that case, `v` isn't called for updates that end up
      * being discarded. `v` may be called from another thread than the caller of this method.
      */
    def updateLazily(k: String, v: () => String, last: Boolean): Unit =
      update(k, v(), last)
  }

  /** A handler that's given exceptions thrown by user code, and can change it or discard it */
  @FunctionalInterface
  abstract class ExceptionHandler {

    /** Handles the passed exception
      *
      * @param exception
      *   exception to handle
      * @return
      *   `None` if the exception should be discarded, or the passed exception or a new one wrapped
      *   in `Some(...)`
      */
    def handle(exception: Throwable): Option[Throwable]
  }

  object ExceptionHandler {

    /** Exception reported to users when an `ExceptionHandler` returned `None` */
    class NoException extends Exception
    def noException(): Throwable = {
      val ex = new NoException
      ex.setStackTrace(Array.empty)
      ex
    }
  }

  /** Details associated to an execute request */
  trait ExecuteRequest {

    /** Metadata of the request */
    def metadata: String

    /** Header of the request */
    def header: MessageHeader

    /** Parent header of the request, if any */
    def parentHeader: Option[MessageHeader]
  }

  /** Details about a Jupyter message header */
  trait MessageHeader {

    /** Unique ID for the message */
    def msgId: String

    /** Message username */
    def userName: String

    /** Unique ID for the session */
    def session: String

    /** Message type */
    def msgType: String

    /** Message protocol version */
    def version: Option[String]

    /** All message header object key-values
      *
      * Values that aren't strings in the header (like `null` or numbers) are passed as JSON.
      */
    def entries: Map[String, String]
  }

}
