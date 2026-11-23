package almond

import java.io.{File, FileOutputStream, PrintStream}

import almond.amm.{AlmondCompilerLifecycleManager, AmmInterpreter}
import almond.api.JupyterApi
import almond.channels.relay.{RelayConnection, RelayFile}
import almond.channels.zeromq.ZeromqThreads
import almond.directives.KernelOptions
import almond.internal.Constants
import almond.interpreter.KernelSession
import almond.interpreter.messagehandlers.MessageHandler
import almond.kernel.{Kernel, KernelThreads}
import almond.kernel.install.{Install, OptionGroups}
import almond.launcher.directives.CustomGroup
import almond.logger.{Level, LoggerContext}
import almond.protocol.RawJson
import almond.lsp.PlasmonLauncher
import almond.util.{ConsoleStreams, ParentProcessWatcher, SigInt}
import almond.util.ThreadUtil.{daemonThreadFactory, singleThreadedExecutionContextExecutorService}
import caseapp._
import caseapp.core.Scala3Helpers._
import caseapp.core.help.HelpFormat
import cats.effect.IO
import coursier.cputil.ClassPathUtil

import java.nio.charset.StandardCharsets
import java.nio.file.Paths
import java.util.concurrent.{LinkedBlockingQueue, ThreadPoolExecutor, TimeUnit}

import scala.language.reflectiveCalls
import scala.concurrent.ExecutionContext
import scala.util.Properties

object ScalaKernel extends CaseApp[Options] {

  override def helpFormat: HelpFormat =
    super.helpFormat.withSortedGroups(Some(OptionGroups.all))

  def run(options: Options, args: RemainingArgs): Unit = {

    // Before anything (the logger, the interpreter, …) holds on to System.out or System.err, so
    // that their output can be sent elsewhere later on (see JupyterApi.redirectConsole)
    ConsoleStreams.install()

    // temporary files of the launcher that exec-ed us
    for (f <- options.deleteOnExit)
      new File(f).deleteOnExit()

    // should make scalac manage opened JARs more carefully
    sys.props("scala.classpath.closeZip") = "true"

    coursierapi.ProxySetup.setup()

    if (Properties.isWin && System.console() != null && coursier.paths.Util.useJni())
      // Enable ANSI output in Windows terminal
      coursier.jniutils.WindowsAnsiTerminal.enableAnsiOutput()

    def logLevelFromEnv =
      Option(System.getenv("ALMOND_LOG_LEVEL")).flatMap { str =>
        Level.fromString(str) match {
          case Left(err) =>
            Console.err.println(
              s"Error parsing log level from environment variable ALMOND_LOG_LEVEL: $err, ignoring it"
            )
            None
          case other =>
            Some(other)
        }
      }
    val maybeLogLevel = options.log
      .map(Level.fromString)
      .orElse(logLevelFromEnv)
      .getOrElse(Right(Level.Warning))
    val logCtx = maybeLogLevel match {
      case Left(err) =>
        Console.err.println(err)
        sys.exit(1)
      case Right(level) =>
        options.logTo match {
          case None =>
            LoggerContext.stderr(level)
          case Some(f) =>
            LoggerContext.printStream(
              level,
              new PrintStream(new FileOutputStream(new File(f), true))
            )
        }
    }

    val log = logCtx(getClass)

    if (options.install)
      Install.installOrError(
        defaultId = "scala",
        defaultDisplayName = "Scala",
        language = "scala",
        options = options.installOptions,
        defaultLogoOpt = Option(
          Thread.currentThread()
            .getContextClassLoader
            .getResource("almond/scala-logo-64x64.png")
        ),
        connectionFileArgs = Install.defaultConnectionFileArgs,
        interruptMode =
          if (options.installOptions.interruptViaMessage)
            Some("message")
          else
            None,
        env = options.installOptions.envMap(),
        extraStartupClassPath = options.extraStartupClassPath,
        javaOptions =
          (if (options.installDebugger) ammonite.debugger.Jdwp.javaOptions else Nil) ++
            options.javaOpt,
        metadata =
          if (options.installDebugger)
            Some(RawJson("""{"debugger":true}""".getBytes(StandardCharsets.UTF_8)))
          else None,
        // already passed to java above
        extraInstallOnlyOptions = Set("--java-opt")
      ) match {
        case Left(e) =>
          log.debug("Cannot install kernel", e)
          Console.err.println(s"Error: ${e.getMessage}")
          sys.exit(1)
        case Right(dir) =>
          println(s"Installed scala kernel under $dir")
          sys.exit(0)
      }

    // Either we're started by the launcher, and connect to it, or we bind the sockets of the
    // connection file ourselves
    val connectionOrRelayFile: Either[String, String] =
      options.relayFile match {
        case Some(relayFile) => Right(relayFile)
        case None =>
          val connectionFile = options.connectionFile.getOrElse {
            Console.err.println(
              "No connection file passed, and installation not asked. Run with --install to install the kernel, " +
                "or pass a connection file via --connection-file to run the kernel."
            )
            sys.exit(1)
          }
          Left(connectionFile)
      }

    // Don't exit if Jupyter sends us SIGINT while no cell is running
    SigInt.installIdleHandler(logCtx)

    // Exit if the Jupyter client that started us goes away without shutting us down
    ParentProcessWatcher.watchFromEnv(logCtx)

    // Keep lsp4j from logging to stderr, that ends up in cell outputs
    almond.lsp.Lsp4jLanguageServer.redirectLogging(logCtx)

    val autoDependencies = options.autoDependencyMap()
    val autoVersions     = options.autoVersionsMap()
    val forceProperties  = options.forceProperties()
    val mavenProfiles    = options.mavenProfiles()
    val extraLinks       = options.extraLinks()
    val predefFiles      = options.predefFiles()
    val dependencies     = options.dependencies()

    val initialColors =
      if (options.color) ammonite.util.Colors.Default
      else ammonite.util.Colors.BlackWhite

    if (autoDependencies.nonEmpty)
      log.debug(
        autoDependencies
          .flatMap {
            case (trigger, auto) =>
              Seq("Auto dependency:", s"  Trigger: $trigger") ++ auto.map(dep => s"  Adds: $dep")
          }
          .mkString(System.lineSeparator())
      )

    val initialClassLoader =
      if (options.specificLoader)
        JupyterApi.getClass.getClassLoader
      else
        Thread.currentThread().getContextClassLoader

    log.debug("Creating interpreter")

    // their values are validated when they're loaded, in the first cell
    val kernelOptionsFromJson = options.readKernelOptions().getOrElse(KernelOptions())

    val threads = {
      val threads0 = ScalaKernelThreads.create("scala-kernel")
      threads0.copy(
        zeromqThreads = threads0.zeromqThreads
          .withMaxMessageSize(options.maxMessageSize0())
          .withReusePort(options.reusePort)
      )
    }

    val interpreter = new ScalaInterpreter(
      params = ScalaInterpreterParams(
        updateBackgroundVariablesEcOpt = Some(threads.updateBackgroundVariablesEc),
        extraRepos = options.extraRepository,
        extraBannerOpt = options.banner,
        extraLinks = extraLinks,
        predefCode = options.predefCode,
        predefFiles = predefFiles,
        dependencies = dependencies,
        automaticDependencies = autoDependencies,
        automaticVersions = autoVersions,
        forceMavenProperties = forceProperties,
        mavenProfiles = mavenProfiles,
        codeWrapper = ammonite.compiler.CodeClassWrapper,
        initialColors = initialColors,
        initialClassLoader = initialClassLoader,
        metabrowse = options.metabrowse,
        metabrowseHost = "localhost",
        metabrowsePort = -1,
        lazyInit = true,
        trapOutput = options.trapOutput,
        quiet = options.quiet,
        disableCache = options.disableCache,
        autoUpdateLazyVals = options.autoUpdateLazyVals,
        autoUpdateVars = options.autoUpdateVars,
        useNotebookCoursierLogger = options.useNotebookCoursierLogger,
        silentImports = options.silentImports,
        outputStyle = options.outputStyle0(),
        allowVariableInspector = options.variableInspector,
        useThreadInterrupt = options.useThreadInterrupt,
        outputDir = options.outputDirectory
          .filter(_.trim.nonEmpty)
          .map(os.Path(_, os.pwd))
          .toLeft {
            options.tmpOutputDirectory
              .getOrElse(true) // Create tmp output dir by default
          },
        toreeMagics = options.toreeMagics.orElse(options.toreeCompatibility).getOrElse(false),
        toreeApiCompatibility =
          options.toreeApi.orElse(options.toreeCompatibility).getOrElse(false),
        compileOnly = options.compileOnly,
        extraClassPath = options.extraClassPath
          .filter(_.trim.nonEmpty)
          .flatMap { input =>
            ClassPathUtil.classPath(input)
              .map(os.Path(_, os.pwd))
          },
        initialCellCount = options.initialCellCount.getOrElse(0),
        upfrontKernelOptions = kernelOptionsFromJson,
        ignoreLauncherDirectivesIn = options.ignoreLauncherDirectivesIn.toSet,
        launcherDirectiveGroups = options.launcherDirectiveGroup.map(CustomGroup(_, "")),
        wrapperNamePrefix = options.wrapperName
          .map(_.trim)
          .filter(_.nonEmpty)
          .getOrElse(ScalaInterpreterParams.defaultWrapperNamePrefix),
        pkgName = options.pkgName
          .map(_.trim)
          .filter(_.nonEmpty)
          .map(_.split('.').filter(_.nonEmpty).toSeq)
          .getOrElse(AmmInterpreter.defaultPkgName),
        logCode = options.logCode,
        debugger = options.runtimeDebugger,
        lsp = options.lsp,
        sessionDirectory = options.sessionDirectory
          .filter(_.trim.nonEmpty)
          .map(os.Path(_, os.pwd)),
        bspSocket = options.bspSocket.filter(_.trim.nonEmpty).map(os.Path(_, os.pwd)),
        plasmon = options.plasmon.filter(_.trim.nonEmpty) match {
          case Some(launcher) => Some(PlasmonLauncher.Command(launcher))
          case None =>
            if (options.lsp)
              Some(PlasmonLauncher.Tag(Constants.plasmonTag, Constants.plasmonTagChanging))
            else None
        }
      ),
      logCtx = logCtx
    )
    log.debug("Created interpreter")

    // Actually init Ammonite interpreter in background

    val initThread = new Thread("interpreter-init") {
      setDaemon(true)
      override def run() =
        try {
          log.debug("Initializing interpreter (background)")
          interpreter.ammInterp
          log.debug("Initialized interpreter (background)")
        }
        catch {
          case t: Throwable =>
            log.error(s"Caught exception while initializing interpreter, exiting", t)
            sys.exit(1)
        }
    }

    initThread.start()

    val session = KernelSession.create(
      options.kernelSessionId.map(_.trim).filter(_.nonEmpty),
      options.username.map(_.trim).filter(_.nonEmpty)
    )

    val fmtMessageHandler: IO[Boolean] => MessageHandler =
      if (options.scalafmt) {
        // thread shuts down after 1 minute of inactivity, automatically re-spawned
        val fmtPool = ExecutionContext.fromExecutorService {
          val executor = new ThreadPoolExecutor(
            1,
            1,
            1L,
            TimeUnit.MINUTES,
            new LinkedBlockingQueue[Runnable],
            // like the coursier pool this used to be, we don't want a fatal error in scalafmt
            // to bring the whole kernel down
            daemonThreadFactory("scalafmt", exitJvmOnFatalError = false)
          )
          executor.allowCoreThreadTimeOut(true)
          executor
        }
        val scalafmt = new Scalafmt(
          fmtPool,
          logCtx,
          session,
          Scalafmt.defaultDialectFor(AlmondCompilerLifecycleManager.compilerVersion)
        )
        scalafmt.messageHandler(_)
      }
      else
        _ => MessageHandler.empty

    log.debug("Running kernel")
    try
      Kernel.create(
        interpreter,
        threads.interpreterEc,
        threads.kernelThreads,
        threads.cancellableEc,
        logCtx,
        fmtMessageHandler,
        options.noExecuteInputFor.map(_.trim).filter(_.nonEmpty).toSet,
        session
      )
        .flatMap { kernel =>
          connectionOrRelayFile match {
            case Left(connectionFile) =>
              kernel.runOnConnectionFile(
                connectionFile,
                "scala",
                threads.zeromqThreads,
                options.leftoverMessages0(),
                autoClose = true,
                lingerDuration = options.lingerDuration,
                bindToRandomPorts =
                  if (options.bindToRandomPorts.getOrElse(true)) Some(Paths.get(connectionFile))
                  else None
              )
            case Right(relayFile) =>
              RelayConnection.connect(RelayFile.read(Paths.get(relayFile))).flatMap { conn =>
                kernel.runOnConnection(conn, options.leftoverMessages0(), options.lingerDuration)
              }
          }
        }
        .unsafeRunSync()(threads.kernelThreads.ioRuntime)
    finally
      interpreter.shutdown()
  }

}
