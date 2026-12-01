package almond.debugger

import java.lang.management.ManagementFactory

import scala.util.Try

/** JVM options running the kernel with a JDWP agent, for the debugger
  *
  * Same as `ammonite.debugger.Jdwp.javaOptions` and `ammonite.debugger.Jdwp.enabledByDefault`, but
  * for a JVM that may not be the current one, like the one the launcher starts the actual kernel
  * with (`JdwpOptionsTests` checks that both agree for the current JVM).
  */
object JdwpOptions {

  /** Whether the debugger should be enabled when not told otherwise: on Java 17 to 23
    *
    * From Java 24, the JDWP agent can only start listening on demand via `onthrow` (see
    * [[javaOptions]]), that slows down exceptions until it does, so users have to opt in.
    */
  def enabledByDefault(javaMajorVersion: Int): Boolean =
    javaMajorVersion >= 17 && javaMajorVersion < 24

  /** Exception class whose throwing initializes JDWP agents started with `onthrow`
    *
    * Thrown by `ammonite.debugger.Jdwp.ensureListening`.
    */
  def onThrowClass: String =
    "ammonite.debugger.StartListening"

  /** JVM options running a JVM of the passed Java version with a JDWP agent
    *
    * From Java 9, the agent only starts listening once the kernel asks it to, rather than when the
    * JVM starts, so that its port (that any local user could connect to) is only open while a
    * debugger gets attached. Up to Java 23, this relies on `onjcmd=y`. JDK 24 removed it (its JDWP
    * agent refuses to start with it), so from Java 24, this relies on `onthrow`, that delays the
    * initialization of the agent until an exception of class [[onThrowClass]] is thrown. `onthrow`
    * requires `launch`, a command the agent runs once initialized, that we pass a no-op.
    */
  def javaOptions(
    javaMajorVersion: Int,
    isWindows: Boolean = scala.util.Properties.isWin
  ): Seq[String] =
    if (javaMajorVersion >= 24) {
      val launch = if (isWindows) "cmd.exe /c rem" else "true"
      Seq(
        "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:0,quiet=y," +
          s"onthrow=$onThrowClass,launch=$launch",
        // so that the kernel can read the address the agent listens on
        "--add-exports=java.base/jdk.internal.vm=ALL-UNNAMED"
      )
    }
    else if (javaMajorVersion >= 9)
      Seq(
        "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:0,quiet=y,onjcmd=y",
        // so that the kernel can read the address the agent listens on
        "--add-exports=java.base/jdk.internal.vm=ALL-UNNAMED",
        // so that the kernel can make the agent start listening
        "--add-opens=jdk.management/com.sun.management.internal=ALL-UNNAMED"
      )
    else
      Seq("-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:0,quiet=y")

  /** Whether the current JVM runs with a JDWP agent started on demand via [[onThrowClass]]
    *
    * That is, one from [[javaOptions]], that users opted into if we're on Java >= 24.
    */
  def currentAgentStartsOnThrow: Boolean =
    Try(ManagementFactory.getRuntimeMXBean.getInputArguments)
      .toOption
      .exists { args =>
        val it    = args.iterator()
        var found = false
        while (!found && it.hasNext) {
          val arg = it.next()
          found = arg.startsWith("-agentlib:jdwp=") &&
            arg.split(',').contains(s"onthrow=$onThrowClass")
        }
        found
      }

  /** Major version of the current JVM */
  def currentJavaMajorVersion: Int = {
    val v = sys.props.getOrElse("java.specification.version", "1.8")
    Try(v.stripPrefix("1.").takeWhile(_.isDigit).toInt).getOrElse(8)
  }
}
