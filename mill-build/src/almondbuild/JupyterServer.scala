package almondbuild

import java.io.File

import scala.jdk.OptionConverters.*
import scala.util.Properties

object JupyterServer {

  def kernelId        = "scala-debug"
  def specialKernelId = "scala-special-debug"

  /** The kernel id of the kernel running a given full Scala version, when several kernels are
    * registered at once.
    */
  def kernelId(scalaVersion: String): String =
    s"$kernelId-${ScalaVersions.binarySuffix(scalaVersion)}"

  /** A command to run JupyterLab: `command` is to be run from the `cwd` directory, with the `env`
    * variables added to the environment.
    */
  final case class Command(
    cwd: os.Path,
    env: Map[String, String],
    command: Seq[String]
  ) {

    /** This command as shell words: a `cd` to `cwd`, `VAR=value` assignments for `env`, then the
      * command itself, each of them quoted as needed. Join them with spaces and pass the result to
      * `eval` in a POSIX shell (bash, zsh, …) to run the command.
      *
      * Paths are made absolute: from a Mill task, `os.Path#toString` gives paths under the
      * workspace relative to the task sandbox (`../mill-workspace/…`), which don't resolve from the
      * shell the command is run in.
      */
    def shellWords: Seq[String] =
      Seq(s"cd ${Command.shellQuote(cwd.toString)} &&") ++
        env.toSeq.map { case (k, v) => s"$k=${Command.shellQuote(v)}" } ++
        command.map(Command.shellQuote)

    /** This command as a single shell command line, to pass to `eval` in a POSIX shell (bash, zsh,
      * …)
      */
    def shellCommand: String =
      shellWords.mkString(" ")
  }
  object Command {
    private def isSafeShellChar(c: Char): Boolean =
      (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') ||
      "_@%+=:,./-".contains(c)
    private def shellQuote(s: String): String =
      if (s.nonEmpty && s.forall(isSafeShellChar)) s
      else "'" + s.replace("'", "'\\''") + "'"
  }

  /** The uv-managed Python environment Jupyter runs from, so that users don't need Jupyter (or even
    * Python) installed: uv creates it on the fly, from the uv project in `project`.
    *
    * @param frozen
    *   whether to use the versions pinned in the lock file of `project` as is
    * @param labFromSources
    *   whether JupyterLab is installed from a checkout of its sources (see [[LabSources]]), and
    *   should run in dev mode
    */
  final case class PythonEnv(
    uv: os.Path,
    project: os.Path,
    frozen: Boolean,
    labFromSources: Boolean
  )
  object PythonEnv {

    /** The environment described by `examples/pyproject.toml`, with the versions pinned in
      * `examples/uv.lock`
      */
    def examples(uv: os.Path, workspace: os.Path): PythonEnv =
      PythonEnv(uv, workspace / "examples", frozen = true, labFromSources = false)
  }

  /** Runs `jupyter` from `python`. `groups` are dependency groups of its project to install on top
    * of the main dependencies.
    */
  def jupyterCommand(
    python: PythonEnv,
    groups: Seq[String],
    jupyterArgs: String*
  ): Seq[String] =
    uvRunCommand(python, groups) ++ Seq("jupyter") ++ jupyterArgs

  def uvRunCommand(python: PythonEnv, groups: Seq[String]): Seq[String] =
    Seq(python.uv.toString, "run", "--project", python.project.toString) ++
      (if (python.frozen) Seq("--frozen") else Nil) ++
      groups.flatMap(group => Seq("--group", group))

  /** The directory with the commands (`jupyter`, …) of the uv-managed environment of
    * [[jupyterCommand]] (with the dependency groups `groups`)
    */
  private def jupyterScriptsDir(
    python: PythonEnv,
    workspace: os.Path,
    groups: Seq[String]
  ): os.Path = {
    val scriptsDir = os.proc(
      uvRunCommand(python, groups),
      "python",
      "-c",
      "import sysconfig; print(sysconfig.get_path('scripts'))"
    ).call(cwd = workspace, stderr = os.Inherit).out.trim()
    os.Path(scriptsDir)
  }

  /** Makes the JupyterLab settings in `examples/jupyterlab-overrides.json` (theme following the
    * system one, 2-space indentation, …) the defaults of the uv-managed environment, for both
    * JupyterLab and the Jupyter Notebook UI. Settings changed by users still take precedence.
    *
    * These are written to the `overrides.d` directory of the JupyterLab application settings, which
    * lives in the Python environment (`<sys.prefix>/share/jupyter/lab/settings` usually):
    * JupyterLab only reads default overrides from there. Returns that directory.
    */
  private def writeSettingsOverrides(
    python: PythonEnv,
    workspace: os.Path,
    groups: Seq[String]
  ): os.Path = {
    val appDir = os.proc(
      uvRunCommand(python, groups),
      "python",
      "-c",
      "from jupyterlab.commands import get_app_dir; print(get_app_dir())"
    ).call(cwd = workspace, stderr = os.Inherit).out.trim()
    os.copy.over(
      workspace / "examples" / "jupyterlab-overrides.json",
      os.Path(appDir) / "settings" / "overrides.d" / "almond.json",
      createFolders = true
    )
    os.Path(appDir) / "settings"
  }

  /** Makes the example notebooks of `examples` available from JupyterLab, under
    * `notebooks/examples`: a symbolic link to `examples`, so that changes made from JupyterLab end
    * up in the example notebooks themselves. Where symbolic links can't be created (Windows without
    * developer mode, …), the notebooks get copied there instead.
    *
    * Nothing is done if `notebooks/examples` already exists, so that a copy edited from JupyterLab
    * doesn't get overwritten.
    */
  private def linkExamples(workspace: os.Path): Unit = {
    val examplesDir = workspace / "examples"
    val dest        = workspace / "notebooks" / "examples"
    if (!os.exists(dest, followLinks = false))
      try os.symlink(dest, os.up / "examples")
      catch {
        case e @ (_: UnsupportedOperationException | _: java.io.IOException) =>
          System.err.println(
            s"Could not create a symbolic link to $examplesDir at $dest ($e), " +
              "copying the example notebooks there instead"
          )
          os.makeDir.all(dest)
          for (notebook <- os.list(examplesDir) if notebook.last.endsWith(".ipynb"))
            os.copy(notebook, dest / notebook.last)
      }
  }

  /** Lets jupyterlab-lsp open the files language servers point to outside of the notebooks
    * directory, the root directory of JupyterLab, like the sources of dependencies that "Jump to
    * definition" leads to
    *
    * JupyterLab only opens files under its root directory. For other files, jupyterlab-lsp opens
    * `.lsp_symlink/<absolute path>` instead, which works if `.lsp_symlink` links to `/` and Jupyter
    * serves hidden files (see its README). Returns the options to pass to JupyterLab for that.
    *
    * Nothing is done if `notebooks/.lsp_symlink` exists, or if symbolic links can't be created.
    */
  private def setupLspNavigation(workspace: os.Path): Seq[String] = {
    val link = workspace / "notebooks" / ".lsp_symlink"
    val linked =
      os.exists(link, followLinks = false) ||
      (try {
        os.symlink(link, os.root)
        true
      }
      catch {
        case e @ (_: UnsupportedOperationException | _: java.io.IOException) =>
          System.err.println(
            s"Could not create a symbolic link to / at $link ($e), " +
              "jupyterlab-lsp won't open files outside of the notebooks directory"
          )
          false
      })
    if (linked) Seq("--ContentsManager.allow_hidden=True")
    else Nil
  }

  /** Whether `labExtensions` includes jupyterlab-lsp */
  private def hasJupyterLabLsp(labExtensions: Seq[os.Path]): Boolean =
    labExtensions.exists { ext =>
      ujson.read(os.read(ext / "package.json"))("name").str == "@jupyter-lsp/jupyterlab-lsp"
    }

  /** Dependency groups of `examples/pyproject.toml` with kernels other than almond, whose kernel
    * specs Jupyter picks up from the uv-managed environment: xeus-python (kernel id `xpython`)
    */
  def kernelGroups = Seq("xeus")

  /** Dependency groups of `examples/pyproject.toml` installed for JupyterLab: JupyterLab extensions
    * (the variable inspector, …), Jupyter AI, and the kernels of [[kernelGroups]]
    */
  def labGroups = Seq("lab", "ai") ++ kernelGroups

  /** Where the kernels are installed from: the almond modules built from sources, published to a
    * local Maven repository
    *
    * @param cs
    *   the `cs` launcher installing the kernels
    * @param appChannel
    *   directory with the almond app descriptor (`almond.json`), the only channel `cs` gets it from
    * @param localRepo
    *   local Maven repository with the almond modules, along with their dependencies on Maven
    *   Central snapshots, if `useMavenSnapshots` is true
    * @param kernelVersion
    *   the version of the almond modules in `localRepo`
    * @param launcherDependency
    *   the dependency of the almond launcher in `localRepo` (like `org:name:version`), that the
    *   special kernel runs
    * @param launcherMainClass
    *   the main class of the almond launcher: cs can't find it on its own, as some of its
    *   dependencies have their own `Main-Class`
    * @param extraOptions
    *   options passed to the kernels running a given Scala version, on top of the usual ones
    */
  final case class KernelSource(
    cs: String,
    appChannel: os.Path,
    localRepo: os.Path,
    useMavenSnapshots: Boolean,
    kernelVersion: String,
    launcherDependency: String,
    launcherMainClass: String,
    extraOptions: Seq[String] = Nil
  ) {
    private def localRepoUri =
      localRepo.toNIO.toUri.toASCIIString
        .stripSuffix("/")
    // Spelled as a URL rather than as the central:maven-snapshots alias, as the coursier the
    // kernels embed predates that alias, and ignores COURSIER_REPOSITORIES altogether when it
    // can't parse it
    private def mavenSnapshots = "https://central.sonatype.com/repository/maven-snapshots"

    /** Options making `cs launch` get the almond app descriptor from `appChannel`, and only from
      * there
      */
    def csChannelArgs: Seq[String] =
      Seq(
        "--channel",
        appChannel.toString,
        "--default-channels=false",
        "--file-channels=false"
      )

    /** Repositories passed to `cs launch`, on top of the default ones */
    def csRepositoryArgs: Seq[String] =
      Seq("-r", localRepoUri) ++
        (if (useMavenSnapshots) Seq("-r", mavenSnapshots) else Nil)

    /** Repositories the kernels resolve from at runtime, as a `COURSIER_REPOSITORIES` value: the
      * special kernel fetches the actual kernel from them, and all the kernels the dependencies
      * users add
      */
    def kernelRepositories: String =
      (Seq(localRepoUri, "ivy2Local", "central") ++
        (if (useMavenSnapshots) Seq(mavenSnapshots) else Nil)).mkString("|")
  }

  /** Options passed to all the kernels */
  private def kernelOptions = Seq(
    "--log",
    "debug",
    // for the variable inspector JupyterLab extension (installed with the lab dependency group)
    "--variable-inspector",
    "--toree-magics",
    "--silent-imports",
    "--use-notebook-coursier-logger"
  )

  /** Installs a kernel the way the installation pages of the documentation do, with a command like
    * `cs launch --use-bootstrap almond:… -- --install`, letting the kernel ask the `jupyter`
    * command in the `PATH` where to install itself. `JUPYTER_DATA_DIR` is set to `jupyterDir` for
    * the installation, so that the kernel ends up in `jupyterDir/kernels` rather than in the
    * Jupyter directory of the user.
    *
    * @param jupyterScriptsDir
    *   directory with the `jupyter` command, put first in the `PATH` of the installation
    * @param app
    *   what `cs launch` runs, along with its options
    * @param logFile
    *   file the kernel writes its logs to, rather than to its standard error
    */
  private def installKernel(
    source: KernelSource,
    javaHome: os.Path,
    jupyterScriptsDir: os.Path,
    jupyterDir: os.Path,
    app: Seq[String],
    kernelId: String,
    name: String,
    logFile: Option[os.Path],
    extraOptions: Seq[String]
  ): Unit = {
    val command = Seq(source.cs, "launch", "--use-bootstrap") ++ app ++ source.csRepositoryArgs ++
      Seq(
        "--",
        "--install",
        // fail rather than install the kernel elsewhere if the jupyter command can't be run
        "--require-jupyter",
        "--id",
        kernelId,
        "--display-name",
        name,
        "--env",
        s"COURSIER_REPOSITORIES=${source.kernelRepositories}"
      ) ++
      kernelOptions ++
      logFile.toSeq.flatMap(f => Seq("--log-to", f.toString)) ++
      extraOptions
    System.err.println(s"Installing kernel $kernelId")
    os.proc(command).call(
      cwd = jupyterDir,
      env = withPathPrefix(JavaHomes.environment(javaHome), Seq(jupyterScriptsDir)) +
        ("JUPYTER_DATA_DIR" -> jupyterDir.toString),
      stdin = "",
      // kept off our stdout, that `show dev.jupyterCmd…` prints the command to
      stdout = os.ProcessOutput.Readlines(System.err.println),
      stderr = os.Inherit
    )
    if (!os.isFile(jupyterDir / "kernels" / kernelId / "kernel.json"))
      sys.error(s"Kernel $kernelId wasn't installed under ${jupyterDir / "kernels"}")
  }

  /** Environment for Jupyter: the JVM at `javaHome` (for the kernels it starts), the kernel specs
    * under `jupyterDir`, and the commands in `extraPath` (the ACP agents Jupyter AI talks to, …)
    */
  private def jupyterEnvironment(
    javaHome: os.Path,
    jupyterDir: os.Path,
    extraPath: Seq[os.Path] = Nil
  ): Map[String, String] = {
    val javaEnv = withPathPrefix(JavaHomes.environment(javaHome), extraPath)
    javaEnv + ("JUPYTER_PATH" -> jupyterDir.toString)
  }

  /** Puts `dirs` first in the `PATH` of `env`, an environment coming from [[JavaHomes.environment]]
    */
  private def withPathPrefix(env: Map[String, String], dirs: Seq[os.Path]): Map[String, String] =
    if (dirs.isEmpty) env
    else {
      // JavaHomes.environment always sets PATH, possibly spelled differently on Windows
      val (pathKey, pathValue) = env.find(_._1.equalsIgnoreCase("PATH")).get
      val newPathValue =
        (dirs.map(_.toString) :+ pathValue).mkString(File.pathSeparator)
      env + (pathKey -> newPathValue)
    }

  /** Extracts a `--classic` flag from the passed arguments, if any: whether the Jupyter Notebook UI
    * (the classic one, at `/tree`) should be the default UI rather than JupyterLab (at `/lab`).
    * Both are served by the same server either way. Returns it along with the remaining arguments.
    */
  private def extractClassic(args: Seq[String]): (Boolean, Seq[String]) = {
    val flag = "--classic"
    (args.contains(flag), args.filterNot(_ == flag))
  }

  /** JupyterLab option making the Jupyter Notebook UI the one the server root redirects to, and the
    * one the URLs the server prints point at. This needs to be set on `LabApp` rather than
    * `ServerApp`: the app the server is started with (`jupyter lab` here) pushes its own
    * `default_url` in the server config, overriding a `--ServerApp.default_url=…` on the command
    * line.
    */
  private def classicOptions: Seq[String] =
    Seq("--LabApp.default_url=/tree")

  /** Extracts a `--mcp` flag from the passed arguments, if any: whether the MCP server of Jupyter
    * AI (the `jupyter_server_mcp` server extension) should be enabled. Returns it along with the
    * remaining arguments.
    */
  private def extractMcp(args: Seq[String]): (Boolean, Seq[String]) = {
    val flag = "--mcp"
    (args.contains(flag), args.filterNot(_ == flag))
  }

  /** JupyterLab options for the MCP server of Jupyter AI (the `jupyter_server_mcp` server
    * extension, that lets MCP clients, like the Claude and Codex personas, run cells, commands,
    * etc. in JupyterLab).
    *
    * That server doesn't check the Jupyter token, nor any other credentials: any local process can
    * drive JupyterLab through it. So it's disabled unless `enabled` is true, and the Jupyter AI
    * personas are told not to use it then (they would connect to the one of another server on the
    * same port otherwise). If it's enabled, it listens on a free port rather than on its default
    * one (3001), so that several servers (from different worktrees, say) don't clash, unless `args`
    * already sets its port. The personas pick that port from the server config.
    */
  private def mcpOptions(enabled: Boolean, args: Seq[String]): Seq[String] =
    if (enabled) {
      val portOpt = "--MCPExtensionApp.mcp_port"
      if (args.exists(arg => arg == portOpt || arg.startsWith(portOpt + "="))) Nil
      else {
        val port = {
          val socket = new java.net.ServerSocket(0, 0, java.net.InetAddress.getLoopbackAddress)
          try socket.getLocalPort
          finally socket.close()
        }
        System.err.println(
          s"Warning: enabling the MCP server of Jupyter AI on localhost:$port. " +
            "It doesn't require any authentication: any local process can run code through it."
        )
        Seq(s"$portOpt=$port")
      }
    }
    else
      Seq(
        // key=value rather than a Python dict literal, so that traitlets merges it with the other
        // --ServerApp.jpserver_extensions options (see baseAddressOptions): mixing both syntaxes
        // makes it collect them in a list, and fail
        "--ServerApp.jpserver_extensions=jupyter_server_mcp=False",
        // a Python literal, as traitlets parses list options with ast.literal_eval
        "--PersonaManager.builtin_mcp_servers=[]"
      )

  /** JupyterLab options for a JupyterLab installed from sources: dev mode, where it serves the
    * application built from the packages of its checkout, still loading prebuilt extensions (those
    * of the Python environment, and the ones built from sources), and still reading the settings of
    * `settingsDir`, the application settings of the Python environment (with the overrides written
    * by [[writeSettingsOverrides]]), rather than those of its checkout
    */
  private def devModeOptions(settingsDir: os.Path): Seq[String] =
    Seq(
      "--dev-mode",
      "--extensions-in-dev-mode",
      s"--LabApp.app_settings_dir=$settingsDir"
    )

  /** Extracts a `--base-address=…` (or `--base-address …`) option from the passed arguments, if
    * any, and returns it along with the remaining arguments.
    */
  private def extractBaseAddress(args: Seq[String]): (Option[String], Seq[String]) = {
    val opt = "--base-address"
    args.indexWhere(a => a == opt || a.startsWith(opt + "=")) match {
      case -1 => (None, args)
      case idx =>
        val arg = args(idx)
        if (arg == opt)
          if (idx + 1 < args.length) (Some(args(idx + 1)), args.patch(idx, Nil, 2))
          else sys.error(s"Missing value for $opt")
        else
          (Some(arg.stripPrefix(opt + "=")), args.patch(idx, Nil, 1))
    }
  }

  /** The path of the passed base address, without trailing `/`, if it's not empty */
  private def baseAddressPath(baseAddress: String): Option[String] =
    Option(new java.net.URI(baseAddress).getPath).map(_.stripSuffix("/")).filter(_.nonEmpty)

  /** Name of the Jupyter server extension redirecting `/` to the base URL of the server, see
    * [[writeRootRedirectExtension]]
    */
  private def rootRedirectExtension = "almond_dev_root_redirect"

  /** Writes, under `dir`, the Python module of the Jupyter server extension redirecting `/` to the
    * base URL of the server, and returns `dir`, to put in `PYTHONPATH`
    *
    * When it has a base URL, Jupyter only serves things under it, and answers `/` with a 404:
    * whatever checks if the server is up by requesting `/` (like the service runners starting the
    * server behind a reverse proxy) would think it isn't.
    */
  private def writeRootRedirectExtension(dir: os.Path): os.Path = {
    val content =
      """from tornado import web
        |
        |
        |def _jupyter_server_extension_points():
        |    return [{"module": __name__}]
        |
        |
        |def _load_jupyter_server_extension(serverapp):
        |    if serverapp.base_url != "/":
        |        options = {"url": serverapp.base_url, "permanent": False}
        |        serverapp.web_app.add_handlers(".*$", [(r"/", web.RedirectHandler, options)])
        |""".stripMargin
    os.write.over(dir / s"$rootRedirectExtension.py", content, createFolders = true)
    dir
  }

  /** JupyterLab options making it assume it's reached at the passed address, typically via a
    * reverse proxy handling TLS (Tailscale serve, …): URLs are displayed with that address, its
    * origin is accepted for CORS / websocket connections, non-local `Host` headers are accepted,
    * and the `X-Forwarded-*` headers set by the proxy are trusted. If the address has a path, it
    * becomes the base URL of the server, and `/` redirects to it (see
    * [[writeRootRedirectExtension]]).
    */
  private def baseAddressOptions(baseAddress: String): Seq[String] = {
    val uri = new java.net.URI(baseAddress)
    if (uri.getScheme == null || uri.getHost == null)
      sys.error(s"Invalid base address '$baseAddress', expected something like https://host:port")
    val origin = {
      val port = if (uri.getPort == -1) "" else s":${uri.getPort}"
      s"${uri.getScheme}://${uri.getHost}$port"
    }
    val baseUrlOpt = baseAddressPath(baseAddress).toSeq.flatMap { path =>
      Seq(
        s"--ServerApp.base_url=$path/",
        s"--ServerApp.jpserver_extensions=$rootRedirectExtension=True"
      )
    }
    Seq(
      s"--ServerApp.custom_display_url=$baseAddress",
      s"--ServerApp.allow_origin=$origin",
      "--ServerApp.allow_remote_access=True",
      "--ServerApp.trust_xheaders=True"
    ) ++ baseUrlOpt
  }

  /** Runs the passed interactive Jupyter command from `workspace`, with the raw terminal I/O
    * inherited (rather than mill's redirected streams, which `os.Inherit` would use), killing it if
    * the JVM exits first (upon Ctrl-C for example). The kernels Jupyter starts pick up the JVM at
    * `javaHome`, via `JAVA_HOME` and `PATH`.
    */
  private def runJupyter(
    command: Seq[String],
    workspace: os.Path,
    jupyterDir: os.Path,
    javaHome: os.Path
  ): Unit = {
    System.err.println(s"JAVA_HOME=$javaHome")
    val proc = os.proc(command).spawn(
      cwd = workspace,
      env = jupyterEnvironment(javaHome, jupyterDir),
      stdin = os.InheritRaw,
      stdout = os.InheritRaw,
      stderr = os.InheritRaw
    )
    val hook: Thread = new Thread("jupyter-stop") {
      override def run() =
        if (proc.isAlive())
          proc.destroy()
    }
    Runtime.getRuntime.addShutdownHook(hook)
    proc.waitFor()
    Runtime.getRuntime.removeShutdownHook(hook)
    val retCode = proc.exitCode()
    if (retCode != 0)
      System.err.println(s"Jupyter command exited with code $retCode")
  }

  // JupyterLab runs in the background, the same way `runBackground` works in Mill: it is
  // started via Mill's `MillBackgroundWrapper` (in "subprocess" mode), which keeps track of
  // the running process in the files below. The wrapper kills JupyterLab and exits as soon as
  // the "newest PID" file doesn't contain its own PID anymore, which happens when a new server
  // takes over, when `jupyterStop` is called, or when the directory gets cleaned.
  private def newestPidFile(backgroundDir: os.Path)  = backgroundDir / "newest-pid"
  private def currentPidFile(backgroundDir: os.Path) = backgroundDir / "currently-running-pid"
  def stderrLog(backgroundDir: os.Path): os.Path     = backgroundDir / "stderr.log"

  private def runningProcess(backgroundDir: os.Path): Option[ProcessHandle] =
    Option(currentPidFile(backgroundDir))
      .filter(os.exists(_))
      .flatMap(f => os.read(f).trim.toLongOption)
      .flatMap(pid => ProcessHandle.of(pid).toScala)
      .filter(_.isAlive)

  /** Stops the JupyterLab server started in the background from `backgroundDir`, if any.
    *
    * @return
    *   whether a server was running
    */
  def stopBackground(backgroundDir: os.Path): Boolean =
    runningProcess(backgroundDir) match {
      case None => false
      case Some(wrapper) =>
        os.write.over(newestPidFile(backgroundDir), "stopped", createFolders = true)
        val deadline = System.currentTimeMillis() + 10000L
        while (wrapper.isAlive && System.currentTimeMillis() < deadline)
          Thread.sleep(100L)
        if (wrapper.isAlive) {
          wrapper.descendants().forEach(_.destroyForcibly())
          wrapper.destroyForcibly()
        }
        true
    }

  private def startBackground(
    javaHome: os.Path,
    wrapperClassPath: Seq[os.Path],
    backgroundDir: os.Path,
    command: Seq[String],
    cwd: os.Path,
    env: Map[String, String]
  ): Seq[os.Path] = {
    // Stop the current server first, so that the logs below only contain the new server's output
    if (stopBackground(backgroundDir))
      System.err.println("Stopped the previous JupyterLab server")
    os.makeDir.all(backgroundDir)
    val stdoutLog  = backgroundDir / "stdout.log"
    val stderrLog0 = stderrLog(backgroundDir)
    val javaExe    = javaHome / "bin" / (if (Properties.isWin) "java.exe" else "java")
    val wrapperArgs = Seq(
      newestPidFile(backgroundDir),
      currentPidFile(backgroundDir),
      backgroundDir / "lock",
      backgroundDir / "log"
    )
    val proc = os.proc(
      javaExe,
      "-cp",
      wrapperClassPath.map(_.toString).mkString(File.pathSeparator),
      "mill.javalib.backgroundwrapper.MillBackgroundWrapper",
      wrapperArgs,
      "<subprocess>",
      command
    ).spawn(
      cwd = cwd,
      env = env,
      stdin = "",
      stdout = stdoutLog,
      stderr = stderrLog0,
      destroyOnExit = false
    )

    // Wait for JupyterLab to print the URLs it can be reached at, and print them
    val deadline = System.currentTimeMillis() + 120000L
    def urlLines(): Seq[String] = {
      val lines = if (os.exists(stderrLog0)) os.read.lines(stderrLog0) else Nil
      lines.dropWhile(!_.contains("is running at")).drop(1).takeWhile(_.contains("://"))
    }
    var urls = urlLines()
    while (urls.isEmpty && proc.isAlive() && System.currentTimeMillis() < deadline) {
      Thread.sleep(500L)
      urls = urlLines()
    }
    if (!proc.isAlive()) {
      val log = if (os.exists(stderrLog0)) os.read.lines(stderrLog0).takeRight(30) else Nil
      System.err.println(log.mkString(System.lineSeparator()))
      sys.error(s"JupyterLab exited early, see $stderrLog0")
    }
    val logFiles = Seq(stdoutLog, stderrLog0)
    val suffix   = if (urls.isEmpty) "" else " at:"
    System.err.println(s"JupyterLab is running in the background$suffix")
    for (line <- urls)
      System.err.println("  " + line.trim)
    System.err.println(
      "JupyterLab is under /lab, and the Jupyter Notebook (classic) UI under /tree: " +
        "switch between them from the View menu (pass --classic to land on /tree)"
    )
    val followCommand =
      if (Properties.isWin) s"Get-Content -Wait $stderrLog0" // PowerShell
      else s"tail -f ${logFiles.mkString(" ")}"
    System.err.println(s"Its output goes to ${logFiles.mkString(" and ")}, follow it with")
    System.err.println(s"  $followCommand")
    System.err.println(
      "Stop it with './mill dev.jupyterStop', or run this command again to restart it"
    )
    logFiles
  }

  /** Installs one kernel per element of `scalaVersions`, plus the special kernel (the almond
    * launcher, that fetches the kernel for the Scala version a notebook asks for at startup), in
    * `jupyterDir/kernels`, with `cs launch` (see [[installKernel]]), relying on the `jupyter`
    * command of the uv-managed environment with the dependency groups `groups`. Kernels installed
    * there earlier are removed first.
    *
    * The kernels log at the debug level, to their standard error by default, which Jupyter servers
    * send to their own output. If `logDir` is specified, each kernel logs to `<kernel id>.log` in
    * it instead.
    */
  private def installKernels(
    python: PythonEnv,
    workspace: os.Path,
    groups: Seq[String],
    source: KernelSource,
    javaHome: os.Path,
    scalaVersions: Seq[String],
    jupyterDir: os.Path,
    logDir: Option[os.Path],
    specialExtraOptions: String*
  ): Unit = {
    val scriptsDir = jupyterScriptsDir(python, workspace, groups)
    os.remove.all(jupyterDir / "kernels")
    os.makeDir.all(jupyterDir / "kernels")
    for (scalaVersion <- scalaVersions)
      installKernel(
        source,
        javaHome,
        scriptsDir,
        jupyterDir,
        Seq(s"almond:${source.kernelVersion}", "--scala", scalaVersion) ++ source.csChannelArgs,
        kernelId(scalaVersion),
        s"Scala $scalaVersion (sources)",
        logDir.map(_ / s"${kernelId(scalaVersion)}.log"),
        source.extraOptions
      )
    installKernel(
      source,
      javaHome,
      scriptsDir,
      jupyterDir,
      Seq(source.launcherDependency, "--main-class", source.launcherMainClass),
      specialKernelId,
      "Scala (special, sources)",
      logDir.map(_ / s"$specialKernelId.log"),
      specialExtraOptions
    )
    System.err.println(s"JUPYTER_PATH=$jupyterDir")
  }

  /** Installs the kernels, one per element of `scalaVersions` plus the special kernel, and returns
    * the command to run JupyterLab with them.
    *
    * The server also serves the Jupyter Notebook UI (the classic one), under `/tree`. `args` may
    * contain `--base-address=…`, `--classic` and `--mcp` (see [[mcpOptions]]), handled here, the
    * rest is passed to JupyterLab.
    *
    * JupyterLab comes with Jupyter AI. Its Claude and Codex personas are enabled if `acpAgentsBin`,
    * added to the `PATH` of JupyterLab, contains the `claude-agent-acp` and `codex-acp` commands
    * (see [[AcpAgents]]).
    *
    * @param scalaVersions
    *   the full Scala versions to install a kernel for
    * @param labExtensions
    *   JupyterLab extensions built from sources to enable, on top of the ones of the Python
    *   environment (see [[LabExtension]])
    */
  def jupyterLabCommand(
    python: PythonEnv,
    javaHome: os.Path,
    source: KernelSource,
    scalaVersions: Seq[String],
    jupyterDir: os.Path,
    args: Seq[String],
    workspace: os.Path,
    acpAgentsBin: Option[os.Path],
    labExtensions: Seq[os.Path]
  ): Command = {

    installKernels(
      python,
      workspace,
      labGroups,
      source,
      javaHome,
      scalaVersions,
      jupyterDir,
      None,
      "--quiet=false"
    )

    val settingsDir = writeSettingsOverrides(python, workspace, labGroups)
    LabExtension.install(labExtensions, jupyterDir)

    os.makeDir.all(workspace / "notebooks")
    linkExamples(workspace)
    val lspNavigationOptions =
      if (hasJupyterLabLsp(labExtensions)) setupLspNavigation(workspace)
      else Nil
    val (baseAddressOpt, args0) = extractBaseAddress(args)
    val (classic, args1)        = extractClassic(args0)
    val (mcp, args2)            = extractMcp(args1)
    val command =
      jupyterCommand(python, labGroups, "lab", "--notebook-dir", "notebooks") ++
        (if (python.labFromSources) devModeOptions(settingsDir) else Nil) ++
        baseAddressOpt.toSeq.flatMap(baseAddressOptions) ++
        (if (classic) classicOptions else Nil) ++
        mcpOptions(mcp, args2) ++
        lspNavigationOptions ++
        args2
    val rootRedirectEnv = baseAddressOpt.flatMap(baseAddressPath).map { _ =>
      val dir = writeRootRedirectExtension(jupyterDir / "python")
      "PYTHONPATH" -> (dir.toString +: sys.env.get("PYTHONPATH").toSeq).mkString(File.pathSeparator)
    }
    Command(
      workspace,
      jupyterEnvironment(javaHome, jupyterDir, acpAgentsBin.toSeq) ++ rootRedirectEnv,
      command
    )
  }

  /** Starts a JupyterLab server in the background, with one kernel per element of `scalaVersions`
    * plus the special kernel, and returns the files its output goes to
    *
    * @param scalaVersions
    *   the full Scala versions to install a kernel for
    * @param labExtensions
    *   JupyterLab extensions built from sources to enable (see [[LabExtension]])
    */
  def jupyterServer(
    python: PythonEnv,
    javaHome: os.Path,
    wrapperClassPath: Seq[os.Path],
    backgroundDir: os.Path,
    source: KernelSource,
    scalaVersions: Seq[String],
    jupyterDir: os.Path,
    args: Seq[String],
    workspace: os.Path,
    acpAgentsBin: Option[os.Path],
    labExtensions: Seq[os.Path]
  ): Seq[os.Path] = {
    val cmd = jupyterLabCommand(
      python,
      javaHome,
      source,
      scalaVersions,
      jupyterDir,
      args,
      workspace,
      acpAgentsBin,
      labExtensions
    )
    System.err.println(s"JAVA_HOME=$javaHome")
    startBackground(
      javaHome,
      wrapperClassPath,
      backgroundDir,
      cmd.command,
      cmd.cwd,
      cmd.env
    )
  }

  /** Runs a Jupyter console on a kernel running Scala `scalaVersion`. `args` are passed to `jupyter
    * console`: a `--kernel=…` there replaces that kernel (`--kernel=xpython` runs xeus-python,
    * say).
    *
    * `jupyter console` passes the standard error of the kernel to the terminal, so the kernels log
    * to files under `logDir` here, rather than flooding the console with their debug logs.
    */
  def jupyterConsole(
    python: PythonEnv,
    javaHome: os.Path,
    source: KernelSource,
    scalaVersion: String,
    jupyterDir: os.Path,
    logDir: os.Path,
    args: Seq[String],
    workspace: os.Path
  ): Unit = {

    os.makeDir.all(logDir)
    installKernels(
      python,
      workspace,
      kernelGroups,
      source,
      javaHome,
      Seq(scalaVersion),
      jupyterDir,
      Some(logDir)
    )

    // jupyter console rejects several --kernel options, so only pass ours if args has none
    val hasKernelArg = args.exists(arg => arg == "--kernel" || arg.startsWith("--kernel="))
    val kernelArgs   = if (hasKernelArg) Nil else Seq(s"--kernel=${kernelId(scalaVersion)}")
    val command =
      jupyterCommand(python, kernelGroups, Seq("console") ++ kernelArgs ++ args*)
    // tail -F, as the kernel creates its log file only once it starts
    if (hasKernelArg)
      System.err.println(
        s"The almond kernels log to <kernel id>.log under $logDir (tail -F to follow them)"
      )
    else {
      val logFile = logDir / s"${kernelId(scalaVersion)}.log"
      System.err.println(s"The kernel logs to $logFile, follow them with")
      System.err.println(s"  tail -F $logFile")
    }
    runJupyter(command, workspace, jupyterDir, javaHome)
  }
}
