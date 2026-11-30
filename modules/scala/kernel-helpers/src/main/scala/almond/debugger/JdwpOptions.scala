package almond.debugger

import scala.util.Try

/** JVM options running the kernel with a JDWP agent, for the debugger
  *
  * Same as `ammonite.debugger.Jdwp.javaOptions` and `ammonite.debugger.Jdwp.enabledByDefault`, but
  * for a JVM that may not be the current one, like the one the launcher starts the actual kernel
  * with (`JdwpOptionsTests` checks that both agree for the current JVM).
  */
object JdwpOptions {

  /** Whether the debugger should be enabled when not told otherwise */
  def enabledByDefault(javaMajorVersion: Int): Boolean =
    javaMajorVersion >= 17

  def javaOptions(javaMajorVersion: Int): Seq[String] =
    if (javaMajorVersion >= 9)
      Seq(
        // the agent only starts listening once the kernel asks it to
        "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:0,quiet=y,onjcmd=y",
        // so that the kernel can read the address the agent listens on
        "--add-exports=java.base/jdk.internal.vm=ALL-UNNAMED",
        // so that the kernel can make the agent start listening
        "--add-opens=jdk.management/com.sun.management.internal=ALL-UNNAMED"
      )
    else
      Seq("-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:0,quiet=y")

  /** Major version of the current JVM */
  def currentJavaMajorVersion: Int = {
    val v = sys.props.getOrElse("java.specification.version", "1.8")
    Try(v.stripPrefix("1.").takeWhile(_.isDigit).toInt).getOrElse(8)
  }
}
