package almondbuild

import java.security.MessageDigest

/** JupyterLab and jupyterlab-lsp built from checkouts of their sources, for the JupyterLab servers
  * of the dev.jupyter* commands
  *
  * JupyterLab then runs in dev mode, serving the application built from the packages of its
  * checkout. It's installed in a Python environment of its own (see [[pythonProject]]), along with
  * the dependencies of `examples/pyproject.toml`. jupyterlab-lsp is built as a prebuilt extension,
  * against the packages of the JupyterLab checkout (see [[buildJupyterLabLsp]]).
  */
object LabSources {

  /** Environment variable pointing at a JupyterLab checkout (absolute path, or relative to the
    * workspace), `work/jupyterlab` by default, if it exists. Set it to an empty value to use the
    * JupyterLab of `examples/pyproject.toml` anyway.
    */
  def jupyterLabEnvVar = "ALMOND_JUPYTERLAB"

  /** Environment variable pointing at a jupyterlab-lsp checkout (absolute path, or relative to the
    * workspace), `work/jupyterlab-lsp` by default, if it exists. Set it to an empty value not to
    * use jupyterlab-lsp.
    */
  def jupyterLabLspEnvVar = "ALMOND_JUPYTERLAB_LSP"

  /** Environment variable pointing at a Plasmon checkout (absolute path, or relative to the
    * workspace), `work/plasmon` by default, if it exists. Set it to an empty value not to use
    * Plasmon. The kernels of the dev.jupyter* commands rely on it to answer LSP requests.
    */
  def plasmonEnvVar = "ALMOND_PLASMON"

  /** Builds the JVM launcher of Plasmon from the checkout `dir`, with Mill output in `outDir`, and
    * returns it
    *
    * The launcher references its dependencies by their absolute paths in the coursier cache: that
    * cache is put under `outDir` too, so that the launcher goes on working as long as `outDir` is
    * around (the default cache, in the home directory, may be gone from one container to the next,
    * say).
    */
  def buildPlasmon(dir: os.Path, outDir: os.Path): os.Path = {
    System.err.println(s"Building Plasmon from $dir")
    // no daemon, which would stay around once the launcher is built
    val res = os.proc(dir / "mill", "--no-daemon", "show", "server.launcher").call(
      cwd = dir,
      env = Map(
        "MILL_OUTPUT_DIR" -> outDir.toString,
        "COURSIER_CACHE"  -> (outDir / "coursier-cache").toString,
        // rather than at the root of the file system it's on, the almond workspace say
        "npm_config_store_dir" -> (outDir / "pnpm-store").toString,
        // what pnpm reads from version 11 on
        "pnpm_config_store_dir" -> (outDir / "pnpm-store").toString
      ),
      stdin = "",
      stderr = os.Inherit
    )
    // like "ref:v0:<hash>:/path/to/launcher"
    val ref = ujson.read(res.out.text()).str
    os.Path(ref.split(":", 4).last)
  }

  /** The checkout `envVar` points at, or `default` if it's not set and exists */
  def checkout(
    env: Map[String, String],
    envVar: String,
    workspace: os.Path,
    default: os.SubPath
  ): Option[os.Path] =
    env.get(envVar).map(_.trim) match {
      case Some("") => None
      case Some(value) =>
        val dir = os.Path(value, workspace)
        if (!os.isDir(dir))
          sys.error(s"$envVar points at $dir, which doesn't exist")
        Some(dir)
      case None =>
        Some(workspace / default).filter(os.isDir(_))
    }

  /** Identifies the state of the sources of a git checkout: its commit, and its uncommitted
    * changes, including untracked files (but for ignored ones, like build outputs). Changes in
    * submodules aren't taken into account.
    */
  def fingerprint(dir: os.Path): String = {
    def git(args: String*): String =
      os.proc("git", args).call(cwd = dir, stderr = os.Inherit).out.text()
    val untracked = git("ls-files", "--others", "--exclude-standard", "-z")
      .split('\u0000')
      .filter(_.nonEmpty)
      .sorted
      .map { f =>
        val p = dir / os.RelPath(f)
        s"$f:${if (os.isFile(p)) os.size(p) + ":" + os.mtime(p) else ""}"
      }
    val digest = MessageDigest.getInstance("SHA-256")
    for (
      part <- Seq(
        git("rev-parse", "HEAD"),
        git("diff", "--ignore-submodules=all", "HEAD")
      ) ++ untracked
    )
      digest.update(part.getBytes("UTF-8"))
    digest.digest().map(b => f"${b & 0xff}%02x").mkString
  }

  /** Command running `args` with the `jlpm` and `hatchling` commands JupyterLab's build relies on
    */
  private def withJlpm(uv: os.Path, args: String*): Seq[String] =
    Seq(
      uv.toString,
      "run",
      "--no-project",
      "--with",
      "hatchling",
      "--with",
      "jupyter-builder",
      "--"
    ) ++ args

  /** Builds the JavaScript packages of the JupyterLab checkout `dir`, and the application dev mode
    * serves (`dev_mode/static`), in the checkout itself
    */
  def buildJupyterLab(uv: os.Path, dir: os.Path): Unit = {
    System.err.println(s"Building JupyterLab from $dir")
    for (args <- Seq(Seq("install"), Seq("run", "build")))
      os.proc(withJlpm(uv, "jlpm" +: args*)).call(
        cwd = dir,
        stdin = "",
        stdout = os.ProcessOutput.Readlines(System.err.println),
        stderr = os.Inherit
      )
  }

  /** Writes, in `dest`, a uv project with the dependencies of `examples/pyproject.toml`, but for
    * JupyterLab, installed from the checkout `jupyterLabDir` (in editable mode), and returns its
    * directory. The versions pinned in `examples/uv.lock` are the starting point of its lock file.
    *
    * The JavaScript part of JupyterLab is built by [[buildJupyterLab]], so the editable install
    * skips it.
    */
  def pythonProject(workspace: os.Path, jupyterLabDir: os.Path, dest: os.Path): os.Path = {
    val pyproject = os.read(workspace / "examples" / "pyproject.toml")
      // JupyterLab 4.6 and later need Python 3.11
      .replaceAll("""(?m)^requires-python = .*$""", """requires-python = ">=3.11"""")
    val extra =
      s"""
         |[tool.uv.sources]
         |jupyterlab = { path = "$jupyterLabDir", editable = true }
         |
         |[tool.uv.extra-build-variables]
         |jupyterlab = { SKIP_JUPYTER_BUILDER = "1" }
         |""".stripMargin
    os.write.over(dest / "pyproject.toml", pyproject + extra, createFolders = true)
    os.copy.over(workspace / "examples" / "uv.lock", dest / "uv.lock")
    dest
  }

  /** Top-level files and directories of jupyterlab-lsp kept across builds */
  private val lspKeptDirs = Set(".yarn", "build", "node_modules")

  /** Builds the jupyterlab-lsp extension from the checkout `dir`, in `dest`, and returns the
    * prebuilt extension
    *
    * Its sources are copied to `dest`. If `jupyterLabDir` is passed, the `@jupyterlab` packages,
    * along with the libraries they share with extensions, are linked to the ones of that JupyterLab
    * checkout (which [[buildJupyterLab]] should have built), so that the extension is built against
    * them.
    *
    * @param uvRun
    *   command running a command from the Python environment of JupyterLab, providing the `jlpm`
    *   and `jupyter labextension` commands
    */
  def buildJupyterLabLsp(
    uvRun: Seq[String],
    dir: os.Path,
    jupyterLabDir: Option[os.Path],
    dest: os.Path
  ): os.Path = {
    val workDir = dest / "sources"
    if (os.exists(workDir))
      for (p <- os.list(workDir) if !lspKeptDirs(p.last))
        os.remove.all(p)
    val files = os.proc("git", "ls-files", "--cached", "--others", "--exclude-standard", "-z")
      .call(cwd = dir)
      .out.text()
      .split('\u0000')
      .filter(_.nonEmpty)
    for (f <- files) {
      val p = dir / os.RelPath(f)
      if (os.isFile(p))
        os.copy(p, workDir / os.RelPath(f), createFolders = true)
    }

    for (labDir <- jupyterLabDir)
      linkJupyterLab(workDir, labDir)

    def run(args: String*): Unit =
      os.proc(uvRun, args).call(
        cwd = workDir,
        // no need for the native modules of some test dependencies
        env = Map("YARN_ENABLE_SCRIPTS" -> "false"),
        stdin = "",
        stdout = os.ProcessOutput.Readlines(System.err.println),
        stderr = os.Inherit
      )
    System.err.println(s"Building jupyterlab-lsp from $dir")
    run("jlpm", "install")
    run("jlpm", "build:schema")
    run("jlpm", "build:meta")
    // the singleton packages of the JupyterLab application dev mode serves, rather than those of
    // the core-meta package, that the JupyterLab extension builder picks in checkouts
    val corePathArgs =
      jupyterLabDir.toSeq.flatMap(dir => Seq("--core-path", (dir / "dev_mode").toString))
    run(Seq("jupyter", "labextension", "build") ++ corePathArgs ++ Seq("packages/jupyterlab-lsp")*)

    val extDir = workDir / "packages" / "jupyterlab-lsp"
    val output = extDir / LabExtension.outputDir(extDir)
    if (!os.isFile(output / "package.json"))
      sys.error(s"Building jupyterlab-lsp didn't write ${output / "package.json"}")
    output
  }

  /** Makes the root `package.json` of the monorepo in `repoDir` resolve the `@jupyterlab` packages,
    * and the libraries they share with extensions, to the ones of the JupyterLab checkout `labDir`
    *
    * These are linked rather than installed, so that there's only one copy of each of these
    * libraries, the one JupyterLab uses: their dependencies resolve to the `node_modules` of the
    * JupyterLab checkout. They're added as dependencies of the monorepo too, so that the packages
    * importing them without declaring them (which got them via other packages so far) still find
    * them. Libraries the packages of `repoDir` declare themselves are left alone, but for the
    * `@jupyterlab`, `@lumino`, and `@rjsf` ones (the latter rendering the forms of JupyterLab),
    * which can't be duplicated.
    */
  private def linkJupyterLab(repoDir: os.Path, labDir: os.Path): Unit = {
    val packageJson = repoDir / "package.json"
    val declared = (packageJson +: os.list(repoDir / "packages").map(_ / "package.json"))
      .filter(os.isFile(_))
      .flatMap { p =>
        val json = ujson.read(os.read(p)).obj
        Seq("dependencies", "devDependencies", "peerDependencies")
          .flatMap(json.get)
          .flatMap(_.obj.keys)
      }
      .toSet
    val alwaysLinked = Seq("@jupyterlab/", "@lumino/", "@rjsf/")

    val labPackages = os.list(labDir / "packages")
      .map(_ / "package.json")
      .filter(os.isFile(_))
      .map(p => ujson.read(os.read(p))("name").str -> (p / os.up))
      .filter(_._1.startsWith("@jupyterlab/"))
    val nodeModules = labDir / "node_modules"
    val shared =
      Seq("@lumino", "@codemirror", "@lezer", "@jupyter", "@rjsf").flatMap { scope =>
        os.list(nodeModules / scope).map(p => s"$scope/${p.last}" -> p)
      } ++
        Seq(
          "react",
          "react-dom",
          "@types/react",
          "@types/react-dom",
          "style-mod",
          "yjs",
          "vscode-jsonrpc",
          "vscode-languageserver-protocol",
          "vscode-languageserver-types",
          "vscode-ws-jsonrpc"
        )
          .map(name => name -> nodeModules / os.RelPath(name))
          .filter(p => os.isDir(p._2))
    val linked = (labPackages ++ shared).filter { case (name, _) =>
      alwaysLinked.exists(name.startsWith) || !declared(name)
    }
    val typeScriptVersion =
      ujson.read(os.read(nodeModules / "typescript" / "package.json"))("version").str

    val json            = ujson.read(os.read(packageJson))
    val resolutions     = json.obj.getOrElseUpdate("resolutions", ujson.Obj()).obj
    val devDependencies = json.obj.getOrElseUpdate("devDependencies", ujson.Obj()).obj
    for ((name, path) <- linked) {
      val link = s"link:${path.toNIO.toRealPath()}"
      resolutions(name) = link
      devDependencies(name) = link
    }
    // same TypeScript as JupyterLab, to read the type declarations of its packages
    resolutions("typescript") = typeScriptVersion
    os.write.over(packageJson, ujson.write(json, indent = 2))
  }
}
