package almond.amm

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import almond.{Execute, JupyterApiImpl, ReplApiImpl, ScalaInterpreter}
import almond.cslogger.NotebookCacheLogger
import almond.logger.LoggerContext
import ammonite.compiler.iface.CodeWrapper
import ammonite.runtime.{Evaluator, Frame, FrameOutputs, Storage}
import ammonite.util.{ImportData, Imports, Name, PredefInfo, Ref, Res}
import coursierapi.{Dependency, Module}
import dependency.ModuleMatcher

import scala.jdk.CollectionConverters._
import scala.language.reflectiveCalls
import scala.util.control.NonFatal

object AmmInterpreter {

  /** A temporary directory for the compiler output, deleted with its content when the JVM exits
    *
    * Not relying on File#deleteOnExit, that os.temp.dir uses by default, as it doesn't delete
    * non-empty directories.
    */
  private def tempOutputDir(): os.Path = {
    val dir = os.temp.dir(prefix = "almond-output", deleteOnExit = false)
    Runtime.getRuntime.addShutdownHook(
      new Thread("almond-output-cleanup") {
        override def run(): Unit =
          try os.remove.all(dir)
          catch { case NonFatal(_) => }
      }
    )
    dir
  }

  // Ammonite's predef imports, but the ones of mainargs, that our Ammonite fork doesn't put on the
  // class path of users any more (these are only used by the @main methods of Ammonite scripts)
  private def ammonitePredefImports = Imports(
    ammonite.interp.Interpreter.predefImports.value
      .filter(_.prefix.map(_.raw) != Seq("_root_", "mainargs"))
  )

  private def almondImports = Imports(
    ImportData("""almond.api.JupyterAPIHolder.value.{
      publish,
      commHandler
    }"""),
    ImportData("almond.api.JupyterAPIHolder.value.publish.display"),
    ImportData("""almond.display.{
      Data,
      Display,
      FileLink,
      Html,
      IFrame,
      Image,
      Javascript,
      Json,
      Latex,
      Markdown,
      Math,
      PrettyPrint,
      ProgressBar,
      Svg,
      Text,
      TextDisplay,
      UpdatableDisplay
    }"""),
    ImportData("""almond.display.Display.{
      html,
      js,
      latex,
      markdown,
      svg,
      text
    }"""),
    ImportData("almond.interpreter.api.DisplayData.DisplayDataSyntax"),
    ImportData("almond.input.Input")
  )

  private def toreeApiCompatibilityImports = Imports(
    ImportData("almond.toree.ToreeCompatibility.KernelToreeOps")
  )

  /** Instantiate an [[ammonite.interp.Interpreter]] to be used from [[ScalaInterpreter]].
    */
  def apply(
    execute0: Execute,
    storage0: Storage,
    replApi: ReplApiImpl,
    jupyterApi: JupyterApiImpl,
    predefCode: String,
    predefFiles: Seq[Path],
    dependencies: Seq[dependency.AnyDependency],
    frames0: Ref[List[Frame]],
    codeWrapper: CodeWrapper,
    extraRepos: Seq[String],
    automaticDependencies: Map[Module, Seq[Dependency]],
    automaticVersions: Map[Module, String],
    forceMavenProperties: Map[String, String],
    mavenProfiles: Map[String, Boolean],
    autoUpdateLazyVals: Boolean,
    autoUpdateVars: Boolean,
    useNotebookCoursierLogger: Boolean,
    silentImports: Boolean,
    logCtx: LoggerContext,
    variableInspectorEnabled: () => Boolean,
    outputStyle: () => almond.OutputStyle,
    outputDir: Either[os.Path, Boolean],
    compileOnly: Boolean,
    addToreeApiCompatibilityImport: Boolean,
    initialSettings: Seq[String],
    wrapperNamePrefix: String,
    pkgName: Seq[String],
    evaluatorHookOpt: Option[HookEvaluator.Hook],
    logCode: Boolean,
    frameOutputs: Option[FrameOutputs],
    beforeProcessLine: Option[(String, Seq[String]) => Unit]
  ): ammonite.interp.Interpreter = {

    val automaticDependenciesMatchers = automaticDependencies
      .iterator
      .collect {
        case (m, l) if m.getOrganization.contains("*") || m.getName.contains("*") =>
          ModuleMatcher(m.getOrganization, m.getName) -> l
      }
      .toVector
    val automaticVersionsMatchers = automaticVersions
      .iterator
      .collect {
        case (m, v) if m.getOrganization.contains("*") || m.getName.contains("*") =>
          ModuleMatcher(m.getOrganization, m.getName) -> v
      }
      .toVector

    val predefFileInfos =
      predefFiles.zipWithIndex.map {
        case (path, idx) =>
          val suffix = if (idx <= 0) "" else s"-$idx"
          PredefInfo(
            Name("FilePredef" + suffix),
            new String(Files.readAllBytes(path), StandardCharsets.UTF_8),
            hardcoded = false,
            Some(path.toAbsolutePath.normalize)
          )
      }

    val log = logCtx(getClass)

    try {

      val addToreeApiCompatibilityImport0 =
        addToreeApiCompatibilityImport && {
          val loader = frames0().head.classloader
          val clsOpt =
            try Some[Class[_]](loader.loadClass("almond.toree.ToreeCompatibility$"))
            catch {
              case _: ClassNotFoundException =>
                None
            }
          if (clsOpt.isEmpty)
            log.error(
              "Ignoring Toree API compatibility option, as sh.almond::scala-kernel-api isn't part of the user class path"
            )
          clsOpt.nonEmpty
        }

      log.info("Creating Ammonite interpreter")

      val interpParams = ammonite.interp.Interpreter.Parameters(
        printer = execute0.printer,
        storage = storage0,
        wd = os.pwd,
        colors = replApi.colors,
        verboseOutput = true, // ???
        alreadyLoadedDependencies = ammonite.main.Defaults.alreadyLoadedDependencies(
          UserDependencies.resourceName(AlmondCompilerLifecycleManager.compilerVersion)
        ),
        wrapperNamePrefix = wrapperNamePrefix,
        pkgName = pkgName.map(Name(_)),
        // like the Ammonite ones, but reloading scripts that changed since they were last loaded
        importHooks = execute0.scriptHooks.importHooks,
        // Ammonite's ones, along with ours (and here too, reloading scripts that changed)
        directiveHooks = execute0.directiveHooks,
        // notebooks can be loaded like scripts too
        scriptReaders = ammonite.runtime.ScriptReader.defaults :+
          (NotebookScriptReader.extension -> NotebookScriptReader),
        frameOutputs = frameOutputs
      )
      val outputDir0 = outputDir match {
        case Left(path)   => Some(path.toNIO)
        case Right(true)  => Some(tempOutputDir().toNIO)
        case Right(false) => None
      }
      val ammInterp0: ammonite.interp.Interpreter =
        new ammonite.interp.Interpreter(
          ammonite.compiler.CompilerBuilder(
            outputDir = outputDir0
          ),
          () => ammonite.compiler.Parsers,
          getFrame = () => frames0().head,
          createFrame = () => {
            val f = replApi.sess.childFrame(frames0().head)
            frames0() = f :: frames0()
            frameOutputs.foreach(_.register(f))
            f
          },
          replCodeWrapper = codeWrapper,
          scriptCodeWrapper = codeWrapper,
          parameters = interpParams
        ) {
          override val compilerManager = new AlmondCompilerLifecycleManager(
            headFrame,
            Some(dependencyComplete),
            Set.empty,
            headFrame.classloader,
            autoUpdateLazyVals,
            autoUpdateVars,
            silentImports,
            variableInspectorEnabled,
            outputStyle,
            outputDir0,
            initialSettings,
            logCtx,
            logCode
          )

          override val eval: Evaluator = {
            val baseEval = Evaluator(headFrame) // super.eval basically
            val eval0 =
              if (compileOnly)
                new CompileOnlyEvaluator(() => headFrame, baseEval)
              else
                evaluatorHookOpt match {
                  case Some(evaluatorHook) =>
                    HookEvaluator(baseEval, evaluatorHook)
                  case None =>
                    baseEval
                }
            beforeProcessLine match {
              case Some(f) => BeforeProcessLineEvaluator(eval0, f)
              case None    => eval0
            }
          }
        }

      // Before running the predefs, so that these can use the parts of the kernel API that rely on
      // the Ammonite interpreter (post-interrupt hooks)
      jupyterApi.setAmmInterp(ammInterp0)

      if (useNotebookCoursierLogger)
        ammInterp0.resolutionHooks.append { fetch =>
          val cache  = fetch.getCache
          val logger = new NotebookCacheLogger(jupyterApi.publish, logCtx)
          val cache0 = cache.withLogger(logger)
          fetch.withCache(cache0)
        }

      val customPredefs = predefFileInfos ++ {
        if (predefCode.isEmpty) Nil
        else Seq(PredefInfo(Name("CodePredef"), predefCode, false, None))
      }
      val extraBridges = Seq(
        (ammonite.repl.ReplBridge.getClass.getName.stripSuffix("$"), "repl", replApi),
        (almond.api.JupyterAPIHolder.getClass.getName.stripSuffix("$"), "kernel", jupyterApi)
      )

      // Ammonite leaves the dependencies already on the user class path out of the dependencies
      // users add, but the automatic dependencies get added after it did, so we do the same for them
      val alreadyLoaded = interpParams.alreadyLoadedDependencies
        .map(dep => (dep.getModule.getOrganization, dep.getModule.getName))
        .toSet

      ammInterp0.resolutionHooks += { f =>
        val extraDependencies = f.getDependencies
          .asScala
          .toVector
          .flatMap { dep =>
            val mod = dependency.Module(
              dep.getModule.getOrganization,
              dep.getModule.getName
            )
            automaticDependencies.getOrElse(
              dep.getModule,
              automaticDependenciesMatchers
                .find(_._1.matches(mod))
                .map(_._2)
                .getOrElse(Nil)
            )
          }
          .filter { dep =>
            !alreadyLoaded((dep.getModule.getOrganization, dep.getModule.getName))
          }
          .map { dep =>
            alreadyLoaded.foldLeft(Dependency.of(dep)) {
              case (dep0, (org, name)) =>
                dep0.addExclusion(org, name)
            }
          }
        val f0 = f.addDependencies(extraDependencies: _*)

        val deps = f0.getDependencies.asScala.toVector
        if (deps.exists(_.getVersion == "_")) {
          val dependencies0 = deps.map { dep =>
            if (dep.getVersion == "_")
              automaticVersions.get(dep.getModule).orElse {
                val mod = dependency.Module(
                  dep.getModule.getOrganization,
                  dep.getModule.getName
                )
                automaticVersionsMatchers.find(_._1.matches(mod)).map(_._2)
              } match {
                case None =>
                  System.err.println(
                    s"Warning: version ${"\"_\""} specified for ${dep.getModule}, " +
                      "but no automatic version available for it"
                  )
                  dep
                case Some(ver) =>
                  dep.withVersion(ver)
              }
            else
              dep
          }
          f0.withDependencies(dependencies0: _*)
        }
        else
          f0
      }

      ammInterp0.repositories() = ammInterp0.repositories() ++
        extraRepos.flatMap { r =>
          almond.Execute.parseRepository(r) match {
            case Left(err) =>
              System.err.println(s"Warning: ignoring repository ($err)")
              Nil
            case Right(repo) =>
              Seq(repo)
          }
        }

      log.debug("Processing dependency-related params")

      if (forceMavenProperties.nonEmpty)
        ammInterp0.resolutionHooks += { fetch =>
          fetch.withResolutionParams(
            fetch
              .getResolutionParams
              .forceProperties(forceMavenProperties.asJava)
          )
        }

      if (mavenProfiles.nonEmpty)
        ammInterp0.resolutionHooks += { fetch =>
          val mavenProfiles0 = mavenProfiles.toVector.map {
            case (p, true)  => p
            case (p, false) => "!" + p
          }
          fetch.withResolutionParams(
            mavenProfiles0.foldLeft(fetch.getResolutionParams)(_.addProfile(_))
          )
        }

      if (dependencies.nonEmpty) {
        log.debug("Loading upfront dependencies")
        val deps = Execute.toCoursierDependencies(ammInterp0.scalaVersion, dependencies)
        ammInterp0.loadIvy(deps: _*) match {
          case Left(err) =>
            throw new DependencyLoadingException(err)
          case Right(loaded) =>
            if (loaded.nonEmpty)
              ammInterp0.headFrame.addClasspath(loaded.map(_.toURI.toURL))
        }
      }

      log.debug("Initializing interpreter predef")

      val imports = ammonite.main.Defaults.replImports ++
        ammonitePredefImports ++
        almondImports ++
        (if (addToreeApiCompatibilityImport0) toreeApiCompatibilityImports else Imports())
      for ((e, _) <- ammInterp0.initializePredef(Nil, customPredefs, extraBridges, imports))
        e match {
          case Res.Failure(msg) =>
            throw new PredefException(msg, None)
          case Res.Exception(t, msg) =>
            throw new PredefException(msg, Some(t))
          case Res.Skip =>
          case Res.Exit(v) =>
            log.warn(s"Ignoring exit request from predef (exit value: $v)")
        }

      log.debug("Initializing Ammonite interpreter")

      ammInterp0.compilerManager.init()

      log.info("Ammonite interpreter initialized")

      ammInterp0
    }
    catch {
      case t: Throwable =>
        log.error("Caught exception while initializing interpreter", t)
        throw t
    }
  }

  final class PredefException(
    msg: String,
    causeOpt: Option[Throwable]
  ) extends Exception(msg, causeOpt.orNull) {
    def describe: String =
      if (causeOpt.isEmpty)
        s"Error while running predef: $msg"
      else
        s"Caught exception while running predef: $msg"
  }

  final class DependencyLoadingException(msg: String)
      extends Exception(s"Error loading upfront dependencies: $msg")

  def defaultPkgName: Seq[String] =
    ammonite.interp.Interpreter.Parameters().pkgName.map(_.raw)

}
