package almond.amm

import java.nio.file.Path

import almond.logger.LoggerContext
import ammonite.compiler.CompilerLifecycleManager
import ammonite.compiler.iface

class AlmondCompilerLifecycleManager(
  headFrame: => ammonite.util.Frame,
  dependencyCompleteOpt: => Option[String => (Int, Seq[String])],
  classPathWhitelist: Set[Seq[String]],
  initialClassLoader: ClassLoader,
  autoUpdateLazyVals: Boolean,
  autoUpdateVars: Boolean,
  silentImports: Boolean,
  variableInspectorEnabled: () => Boolean,
  outputStyle: () => almond.OutputStyle,
  outputDir: Option[Path],
  initialSettings: Seq[String],
  logCtx: LoggerContext,
  logCode: Boolean
) extends CompilerLifecycleManager(
      headFrame,
      dependencyCompleteOpt,
      classPathWhitelist,
      initialClassLoader,
      outputDir,
      initialSettings
    ) {
  private var cachedParseMethod: (Class[_], java.lang.reflect.Method) = null

  private def parseMethod(cls: Class[_]): java.lang.reflect.Method = {
    val cached = cachedParseMethod
    if (cached != null && (cached._1 eq cls)) cached._2
    else {
      // parse method that needs to be put back in Ammonite's public API
      val m = cls.getMethod(
        "$anonfun$preprocessor$2",
        cls,
        classOf[String],
        classOf[String]
      )
      cachedParseMethod = (cls, m)
      m
    }
  }

  override def preprocess(fileName: String): iface.Preprocessor =
    synchronized {
      if (compiler == null) init(force = true)
      val m = parseMethod(compiler.getClass)
      new AlmondPreprocessor(
        m.invoke(null, compiler, fileName, _)
          .asInstanceOf[Either[String, Seq[scala.tools.nsc.Global#Tree]]],
        autoUpdateLazyVals,
        autoUpdateVars,
        silentImports,
        variableInspectorEnabled,
        outputStyle,
        logCtx,
        logCode
      )
    }
}

object AlmondCompilerLifecycleManager {

  /** The version of the compiler we run */
  private[almond] def compilerVersion: String =
    scala.util.Properties.versionNumberString

  private[almond] val isAtLeast_2_12_7 = {
    val v = scala.util.Properties.versionNumberString
    !v.startsWith("2.11.") && (!v.startsWith("2.12.") ||
    v.stripPrefix("2.12.").takeWhile(_.isDigit).toInt >= 7)
  }

  def closeCompiler(compiler: iface.Compiler): Unit =
    compiler match {
      case c: ammonite.compiler.Compiler =>
        // Global only has a close method - and is only a Closeable - from 2.12.9. We're built
        // with 2.12.8 for Scala 2.12, and run with the later 2.12.x versions too.
        c.compiler match {
          case closeable: java.io.Closeable => closeable.close()
          case _                            =>
        }
      case _ =>
        sys.error(s"Unrecognized compiler instance type: $compiler (${compiler.getClass})")
    }

}
