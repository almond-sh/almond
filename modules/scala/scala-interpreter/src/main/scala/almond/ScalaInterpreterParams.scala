package almond

import java.nio.file.Path

import almond.amm.{AmmInterpreter, HookEvaluator}
import almond.directives.KernelOptions
import almond.launcher.directives.CustomGroup
import almond.protocol.KernelInfo
import ammonite.compiler.iface.CodeWrapper
import ammonite.compiler.CodeClassWrapper
import ammonite.util.Colors
import coursierapi.{Dependency, Module}

import scala.concurrent.ExecutionContext

final case class ScalaInterpreterParams(
  updateBackgroundVariablesEcOpt: Option[ExecutionContext] = None,
  extraRepos: Seq[String] = Nil,
  extraBannerOpt: Option[String] = None,
  extraLinks: Seq[KernelInfo.Link] = Nil,
  predefCode: String = "",
  predefFiles: Seq[Path] = Nil,
  dependencies: Seq[dependency.AnyDependency] = Nil,
  automaticDependencies: Map[Module, Seq[Dependency]] = Map(),
  automaticVersions: Map[Module, String] = Map(),
  forceMavenProperties: Map[String, String] = Map(),
  mavenProfiles: Map[String, Boolean] = Map(),
  codeWrapper: CodeWrapper = CodeClassWrapper,
  initialColors: Colors = Colors.Default,
  initialClassLoader: ClassLoader = Thread.currentThread().getContextClassLoader,
  metabrowse: Boolean = false,
  metabrowseHost: String = "localhost",
  metabrowsePort: Int = -1,
  lazyInit: Boolean = false,
  trapOutput: Boolean = false,
  quiet: Boolean = true,
  disableCache: Boolean = false,
  autoUpdateLazyVals: Boolean = true,
  autoUpdateVars: Boolean = true,
  useNotebookCoursierLogger: Boolean = false,
  silentImports: Boolean = false,
  // kept for compatibility, use outputStyle = OutputStyle.Last instead
  lastValueOnly: Boolean = false,
  outputStyle: OutputStyle = OutputStyle.Default,
  allowVariableInspector: Option[Boolean] = None,
  useThreadInterrupt: Boolean = false,
  outputDir: Either[os.Path, Boolean] = Right(true),
  toreeMagics: Boolean = false,
  toreeApiCompatibility: Boolean = false,
  compileOnly: Boolean = false,
  extraClassPath: List[os.Path] = Nil,
  initialCellCount: Int = 0,
  upfrontKernelOptions: KernelOptions = KernelOptions(),
  ignoreLauncherDirectivesIn: Set[String] = Set.empty,
  launcherDirectiveGroups: Seq[CustomGroup] = Nil,
  initialSettings: Seq[String] = Seq("-deprecation", "-feature"),

  /* Spark 3.5.1 expects `cmd` in `org.apache.spark.sql.catalyst.encoders.OuterScopes`.
   * This name is confusing to users and `cell` is more obvious. If you want to change that
   * while not breaking Spark, you need to customize `CodeClassWrapper` so
   * `org.apache.spark.sql.catalyst.encoders.OuterScopes.addOuterScope(this)`
   * calls are automatically added.
   */
  wrapperNamePrefix: String = ScalaInterpreterParams.defaultWrapperNamePrefix,
  pkgName: Seq[String] = AmmInterpreter.defaultPkgName,
  evaluatorHookOpt: Option[HookEvaluator.Hook] = None,
  logCode: Boolean = false,
  // whether to support the JupyterLab debugger (requires the kernel to run with a JDWP agent)
  debugger: Boolean = false,
  lsp: Boolean = false,
  // where the code of each cell, and its byte code, are written, like Ammonite session directories
  sessionDirectory: Option[os.Path] = None,
  // UNIX domain socket a BSP server for the session listens on (requires a session directory)
  bspSocket: Option[os.Path] = None,
  // how Plasmon is run, if it answers LSP requests, via the BSP server
  plasmon: Option[almond.lsp.PlasmonLauncher] = None
)

object ScalaInterpreterParams {
  def defaultWrapperNamePrefix: String = "cmd"
}
