package almond.kernel.install

import java.io.{ByteArrayOutputStream, File, InputStream}
import java.net.{URI, URL}
import java.nio.file.{Files, LinkOption, Path, Paths, StandardCopyOption}
import java.nio.file.attribute.PosixFilePermissions
import java.util.jar.{Attributes, Manifest}
import java.util.zip.ZipFile

import almond.kernel.util.{JupyterPath, OS}
import almond.protocol.{ActualMap, KernelSpec, Protocol, RawJson}

import scala.annotation.tailrec
import scala.jdk.CollectionConverters._

object Install {

  import com.github.plokhotnyuk.jsoniter_scala.core._

  private def listDir(dir: Path): Seq[Path] = {
    val stream = Files.list(dir)
    try stream.iterator().asScala.toVector
    finally stream.close()
  }

  // Doesn't follow symbolic links: these get deleted, not what they point to
  private def deleteRecursively(f: Path): Unit = {
    if (Files.isDirectory(f, LinkOption.NOFOLLOW_LINKS))
      listDir(f).foreach(deleteRecursively)

    Files.deleteIfExists(f)
  }

  // Same rule as jupyter_client for kernel names, minus "." and "..", which would
  // make us install the kernel in the kernels directory itself, or in its parent
  private val kernelIdPattern = "^[a-zA-Z0-9._-]+$".r.pattern

  /** Adds what all almond-based kernels support to kernel spec metadata
    *
    * For now, that's CurveZMQ transport encryption (JEP 145): the kernel channels use the CurveZMQ
    * keys of connection files if they have some (see [[almond.channels.zeromq.ZeromqConnection]]),
    * and clients only pass such keys to kernels advertising `"curve"` in
    * `metadata.supported_encryption`.
    */
  private[almond] def withDefaultMetadata(metadata: Option[RawJson]): RawJson = {
    val codec = ActualMap.codec[RawJson]
    val map   = metadata.fold(Map.empty[String, RawJson])(m => readFromArray(m.value)(codec).map)
    val key   = "supported_encryption"
    val map0 =
      if (map.contains(key)) map
      else {
        val value = "[\"" + almond.channels.CurveKeys.encryptionScheme + "\"]"
        map + (key -> RawJson(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
      }
    RawJson(writeToArray(ActualMap(map0))(codec))
  }

  def validKernelId(kernelId: String): Boolean =
    kernelIdPattern.matcher(kernelId).matches() && kernelId != "." && kernelId != ".."

  private def readFully(is: => InputStream): Array[Byte] = {

    var is0: InputStream = null

    try {
      is0 = is

      val buffer = new ByteArrayOutputStream
      val data   = Array.ofDim[Byte](16384)

      var nRead = 0
      while ({
        nRead = is0.read(data, 0, data.length)
        nRead != -1
      })
        buffer.write(data, 0, nRead)

      buffer.flush()
      buffer.toByteArray
    }
    finally
      if (is0 != null)
        is0.close()
  }

  /** Installs a Jupyter kernel.
    *
    * @param ownerOnly
    *   whether to make kernel.json readable only by its owner (on POSIX file systems), as it can
    *   contain secrets in its environment variables
    */
  def installIn(
    kernelId: String,
    spec: KernelSpec,
    jupyterPath: Either[Path, JupyterPath],
    logo64PngOpt: Option[URL] = None,
    force: Boolean = false,
    copyLauncher: Boolean = false,
    ownerOnly: Boolean = false
  ): Path = {

    if (!validKernelId(kernelId))
      throw new InstallException.InvalidKernelId(kernelId)

    // About the logo, don't know if other formats / sizes are allowed.

    // Ensure we can read that one upfront
    val logoContentOpt = logo64PngOpt.map(url => readFully(url.openStream()))

    val jupyterDir = jupyterPath match {
      case Left(p) => p
      case Right(j) =>
        j.paths.headOption.getOrElse(
          throw new InstallException.JupyterDirectoryTypeNotFound(j.name)
        )
    }

    val dir = jupyterDir.resolve(kernelId)

    if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS))
      if (!force)
        throw new InstallException.InstallDirAlreadyExists(dir)
      else if (Files.isSymbolicLink(dir))
        // only removing the link, not what it points to
        Files.delete(dir)
      else
        // not deleting dir itself - on Windows, sometimes running into java.nio.file.AccessDeniedException in
        // createDirectories below else
        listDir(dir).foreach(deleteRecursively)

    Files.createDirectories(dir)

    if (!Files.exists(dir))
      throw new Exception(s"Could not create $dir")

    val spec0 =
      if (copyLauncher)
        launcherPos(spec.argv) match {
          case None =>
            throw new Exception(
              s"Can't copy launcher, launcher argument in command ${spec.argv.mkString(" ")} cannot be found"
            )
          case Some((launcher0, pos)) =>
            val dest   = dir.resolve("launcher.jar")
            val source = Paths.get(launcher0)
            if (!Files.exists(source))
              throw new Exception(s"Launcher $launcher0 in kernel spec command not found")
            if (!Files.isRegularFile(source))
              throw new Exception(
                s"Launcher $launcher0 in kernel spec command is not a regular file"
              )
            // Not using COPY_ATTRIBUTES, as it would copy the owner of the source too. When
            // installing as root a launcher bootstrapped by a regular user, that user would end up
            // owning a launcher run by all users.
            Files.copy(source, dest, StandardCopyOption.REPLACE_EXISTING)
            if (dest.getFileSystem.supportedFileAttributeViews.contains("posix"))
              Files.setPosixFilePermissions(dest, PosixFilePermissions.fromString("rwxr-xr-x"))
            spec.copy(
              argv = spec.argv.updated(pos, spec.argv(pos).replace(launcher0, dest.toString))
            )
        }
      else
        spec

    val kernelJsonContent = writeToArray(spec0, WriterConfig.withIndentionStep(2))

    val kernelJson = dir.resolve("kernel.json")
    if (ownerOnly && dir.getFileSystem.supportedFileAttributeViews.contains("posix")) {
      // creating the file with the right permissions upfront, so that its content is never
      // readable by others
      Files.deleteIfExists(kernelJson)
      Files.createFile(
        kernelJson,
        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
      )
    }
    Files.write(kernelJson, kernelJsonContent)
    for (b <- logoContentOpt)
      Files.write(dir.resolve("logo-64x64.png"), b)

    dir
  }

  private def mainClass(jar: String): String = {
    val zf = new ZipFile(new File(jar))
    val mf =
      try {
        val ent = zf.getEntry("META-INF/MANIFEST.MF")
        if (ent == null)
          sys.error(s"No manifest found in $jar")
        val is = zf.getInputStream(ent)
        try new Manifest(is)
        finally is.close()
      }
      finally zf.close()
    val attr = mf.getMainAttributes()
    Option(attr.getValue(Attributes.Name.MAIN_CLASS)).getOrElse {
      sys.error(s"No main class found in $jar")
    }
  }

  /** Normalizes the value of the `coursier.mainJar` property to a path.
    *
    * Paths.get throws if given paths like "/C:/foo" on Windows, hence the URI stuff for absolute
    * paths. The multi-argument URI constructor escapes characters that are illegal in URIs, like
    * spaces.
    */
  def mainJarPath(mainJar: String): String =
    if (mainJar.startsWith("/"))
      Paths.get(new URI("file", null, mainJar, null)).toString
    else
      mainJar

  /** The home directory of the JVM we run on.
    *
    * On Java 8, `java.home` points at the `jre` directory of JDKs, so we take its parent in that
    * case.
    */
  def currentJavaHome(): Path = {
    val home = Paths.get(sys.props("java.home")).toAbsolutePath.normalize
    val parentIsJdkHome = home.getFileName != null &&
      home.getFileName.toString == "jre" &&
      home.getParent != null &&
      javaCommandIn(home.getParent).exists(Files.isRegularFile(_))
    if (parentIsJdkHome) home.getParent
    else home
  }

  private def javaCommandIn(javaHome: Path): Option[Path] = {
    val bin = javaHome.resolve("bin")
    val candidates =
      if (OS.current == OS.Windows) Seq(bin.resolve("java.exe"), bin.resolve("java"))
      else Seq(bin.resolve("java"))
    candidates.find(Files.isRegularFile(_))
  }

  /** The `java` command of the JVM we run on, as an absolute path if it can be found, or just
    * `java` (looked up in `PATH`) else
    *
    * This is the command of [[currentJavaHome]], so that it's consistent with the `JAVA_HOME` we
    * set in kernel specs (on Java 8, this uses `bin/java` of the JDK rather than `jre/bin/java`).
    */
  def currentJavaCommand(): String =
    javaCommandIn(currentJavaHome())
      .map(_.toString)
      .getOrElse("java")

  /** Gets the command that launched the current application if possible.
    *
    * Works if the coursier launcher is involved.
    *
    * @param filterOutArgs:
    *   arguments to filter-out
    */
  def currentAppCommand(
    extraStartupClassPath: Seq[String],
    filterOutArgs: Set[String] = Set.empty
  ): Option[List[String]] =
    currentAppCommand0(extraStartupClassPath, _.filter(!filterOutArgs(_)))

  private def currentAppCommand0(
    extraStartupClassPath: Seq[String],
    processArgs: List[String] => List[String]
  ): Option[List[String]] =
    for {
      mainJar <- sys.props.get("coursier.mainJar")
      mainJar0 = mainJarPath(mainJar)
      mainArgs = Iterator.from(0)
        .map(i => s"coursier.main.arg-$i")
        .map(sys.props.get)
        .takeWhile(_.nonEmpty)
        .flatten
        .toList
      cp = (extraStartupClassPath :+ mainJar0).mkString(File.pathSeparator)
    } yield currentJavaCommand() :: "-cp" :: cp :: mainClass(mainJar0) :: processArgs(mainArgs)

  // Options of Options (and --install), that only matter when installing the kernel. These
  // must not end up in the command of the installed kernel: their values would be visible
  // to all local users via ps, and --env values in particular can be secrets.
  // Should be kept in sync with Options (InstallArgsTests in scala-kernel checks that).
  private val installOnlyFlags = Set(
    "--install",
    "--force",
    "-f",
    "--global",
    "--require-jupyter",
    "--interrupt-via-message",
    "--copy-launcher"
  )
  private val installOnlyOptions = Set(
    "--id",
    "--display-name",
    "--name",
    "-N",
    "--jupyter-path",
    "--jupyter-command",
    "--logo",
    "--arg",
    "--command",
    "--env"
  )

  /** Removes the install-only options (like `--install`, `--env`, `--id`, …) and their values from
    * the arguments of the current app
    *
    * @param extraInstallOnlyOptions
    *   other options taking a value to remove, like `--java-opt` for the kernel
    */
  def withoutInstallArgs(
    args: List[String],
    extraInstallOnlyOptions: Set[String] = Set.empty
  ): List[String] = {
    val installOnlyOptions0 = installOnlyOptions ++ extraInstallOnlyOptions
    def hasValue(arg: String, names: Set[String]) =
      names.exists(name => arg.startsWith(name + "="))
    @tailrec
    def helper(args: List[String], acc: List[String]): List[String] =
      args match {
        case Nil                                        => acc.reverse
        case "--" :: _                                  => acc.reverse ::: args
        case h :: t if installOnlyFlags(h)              => helper(t, acc)
        case h :: t if hasValue(h, installOnlyFlags)    => helper(t, acc)
        case h :: t if installOnlyOptions0(h)           => helper(t.drop(1), acc)
        case h :: t if hasValue(h, installOnlyOptions0) => helper(t, acc)
        case h :: t                                     => helper(t, h :: acc)
      }
    helper(args, Nil)
  }

  /** Gets the command that launched the current application if possible.
    *
    * Works if the current app is launched via a single JAR, specifying a main class in its
    * manifest.
    *
    * @param filterOutArgs:
    *   arguments to filter-out
    */
  def fatJarCurrentAppCommand(filterOutArgs: Set[String] = Set.empty): Option[List[String]] =
    for {
      mainJar <- Option(getClass.getProtectionDomain.getCodeSource)
        .flatMap(s => Option(s.getLocation))
        .flatMap(u => scala.util.Try(Paths.get(u.toURI).toFile.getAbsolutePath).toOption)
      command <- sys.props.get("sun.java.command")
      mainArgs = command
        .split("\\s+")
        .drop(1) // drop launcher path (should be mainJar)
        .filter(!filterOutArgs(_))
        .toList
    } yield currentJavaCommand() :: "-jar" :: mainJar :: mainArgs

  private def isJavaCommand(command: String): Boolean = {
    val name = command.split("[/\\\\]").lastOption.getOrElse(command)
    name == "java" || name.equalsIgnoreCase("java.exe")
  }

  def launcherPos(command: List[String]): Option[(String, Int)] =
    command match {
      case h :: t if isJavaCommand(h) =>
        @tailrec
        def helper(l: List[(String, Int)]): Option[(String, Int)] =
          l match {
            case Nil =>
              None
            case (h, _) :: t =>
              if (h == "-cp")
                t.headOption.map { case (arg, n) =>
                  // assuming the launcher is last here…
                  (arg.split(File.pathSeparator).last, n + 1)
                }
              else if (h == "-jar")
                t.headOption.map { case (arg, n) => (arg, n + 1) }
              else if (h.startsWith("-"))
                helper(t)
              else
                None
          }

        helper(t.zipWithIndex)
      case _ =>
        None
    }

  def defaultConnectionFileArgs: Seq[String] =
    Seq("--connection-file", "{connection_file}")

  /** Adds the connection file arguments to a kernel command
    *
    * They go before any `--`: what follows it is passed as is to the actual kernel by the launcher,
    * which needs the connection file itself.
    */
  def withConnectionFileArgs(cmd: Seq[String], connectionFileArgs: Seq[String]): Seq[String] = {
    val (before, after) = cmd.span(_ != "--")
    before ++ connectionFileArgs ++ after
  }

  def install(
    defaultId: String,
    defaultDisplayName: String,
    language: String,
    options: Options,
    extraStartupClassPath: Seq[String] = Nil,
    defaultLogoOpt: Option[URL] = None,
    connectionFileArgs: Seq[String] = defaultConnectionFileArgs,
    interruptMode: Option[String] = None
  ): Path =
    install(
      defaultId,
      defaultDisplayName,
      language,
      options,
      defaultLogoOpt,
      connectionFileArgs,
      interruptMode,
      Map.empty,
      extraStartupClassPath
    )

  def install(
    defaultId: String,
    defaultDisplayName: String,
    language: String,
    options: Options,
    defaultLogoOpt: Option[URL],
    connectionFileArgs: Seq[String],
    interruptMode: Option[String],
    env: Map[String, String],
    extraStartupClassPath: Seq[String]
  ): Path =
    install(
      defaultId,
      defaultDisplayName,
      language,
      options,
      defaultLogoOpt,
      connectionFileArgs,
      interruptMode,
      env,
      extraStartupClassPath,
      Nil,
      None,
      Set.empty
    )

  /** @param javaOptions
    *   JVM options of the kernel, when its command is that of the current app
    * @param metadata
    *   metadata of the kernel spec, like `{"debugger": true}`
    * @param extraInstallOnlyOptions
    *   options of the current app taking a value, that shouldn't be written in the kernel spec,
    *   like `--java-opt` for the kernel, whose values are already passed via `javaOptions`
    */
  def install(
    defaultId: String,
    defaultDisplayName: String,
    language: String,
    options: Options,
    defaultLogoOpt: Option[URL],
    connectionFileArgs: Seq[String],
    interruptMode: Option[String],
    env: Map[String, String],
    extraStartupClassPath: Seq[String],
    javaOptions: Seq[String],
    metadata: Option[RawJson],
    extraInstallOnlyOptions: Set[String]
  ): Path = {

    val jupyterCommand = options.jupyterCommand.getOrElse(JupyterDirectories.defaultCommand)
    val jupyterDirsOpt =
      if (jupyterCommand.trim.isEmpty)
        if (options.requireJupyter)
          throw new InstallException.CannotGetJupyterDirectories("empty jupyter command")
        else
          None
      else
        JupyterDirectories.get(jupyterCommand) match {
          case Right(dirs) => Some(dirs)
          case Left(err) if options.requireJupyter =>
            throw new InstallException.CannotGetJupyterDirectories(
              s"running '$jupyterCommand' failed: $err"
            )
          case Left(err) =>
            warn(
              s"Warning: could not get the Jupyter directories via '$jupyterCommand': $err" +
                System.lineSeparator() +
                "Using default Jupyter directories instead. Pass --jupyter-command with the path " +
                "of the jupyter command of your Jupyter installation, or --jupyter-path, " +
                "if Jupyter doesn't find the kernel."
            )
            None
        }

    val path =
      options.jupyterPath match {
        case Some(p) => Left(Paths.get(p))
        case None =>
          if (options.global)
            if (OS.current == OS.Windows && JupyterPath.System.paths.isEmpty)
              // No system-wide directory on Windows if we don't know the Python prefix of
              // Jupyter (see JupyterPaths.systemPaths), so we try to infer it from jupyter.exe
              jupyterDirsOpt.flatMap(_.envKernelsDir) match {
                case Some(dir) => Left(dir)
                case None      => throw new InstallException.CannotFindGlobalJupyterDirectory
              }
            else
              Right(JupyterPath.System)
          else
            jupyterDirsOpt match {
              case Some(dirs) => Left(dirs.userKernelsDir)
              case None       => Right(JupyterPath.User)
            }
      }

    // When the kernel command is the one of the current app, the kernel runs on the JVM we
    // run on, that might not be on PATH (like when coursier downloaded it). The kernel also
    // gets that JVM as JAVA_HOME, so that the processes it starts default to it too.
    val (cmd, defaultEnv) =
      options.command.map(_.trim).filter(_.nonEmpty) match {
        case Some(command) =>
          val cmd0 = command
            .split("\\s+")
            .toSeq
          (cmd0, Map.empty[String, String])
        case None =>
          if (options.arg.isEmpty) {
            val cmd0 =
              Install.currentAppCommand0(
                extraStartupClassPath,
                withoutInstallArgs(_, extraInstallOnlyOptions)
              ).getOrElse {
                throw new InstallException.CannotGetKernelCommand
              }
            // JVM options go right after the java command
            val cmd1 = cmd0.take(1) ::: javaOptions.toList ::: cmd0.drop(1)
            (cmd1, Map("JAVA_HOME" -> currentJavaHome().toString))
          }
          else
            (options.arg, Map.empty[String, String])
      }

    val logoOpt =
      options.logo match {
        case None =>
          defaultLogoOpt
        case Some("") =>
          None
        case Some(f) =>
          Some(Paths.get(f).toUri.toURL)
      }

    val dir = Install.installIn(
      options.id.getOrElse(defaultId),
      KernelSpec(
        argv = withConnectionFileArgs(cmd, connectionFileArgs).toList,
        display_name = options.displayName.getOrElse(defaultDisplayName),
        language = language,
        // Lets launchers know we support the kernel startup handshake (JEP 66) - the launcher
        // and the kernel accept registration files rather than connection files
        kernel_protocol_version = Some(Protocol.versionStr),
        interrupt_mode = interruptMode,
        // values passed explicitly, like via --env, win
        env = ActualMap(defaultEnv ++ env),
        metadata = Some(withDefaultMetadata(metadata))
      ),
      path,
      logo64PngOpt = logoOpt,
      force = options.force,
      copyLauncher = options.copyLauncher0,
      // Only the user needs to read kernels installed in their own kernel directory. Kernels
      // installed globally or via --jupyter-path can be meant for other users too.
      ownerOnly = options.jupyterPath.isEmpty && !options.global
    )

    for (dirs <- jupyterDirsOpt; message <- checkVisibility(dirs, dir))
      warn(message)

    dir
  }

  private def warn(message: String): Unit =
    System.err.println(message)

  private def samePath(a: Path, b: Path): Boolean =
    a.toAbsolutePath.normalize == b.toAbsolutePath.normalize ||
    Files.exists(a) && Files.exists(b) && Files.isSameFile(a, b)

  /** Checks whether Jupyter is going to pick the kernel installed in `kernelDir`
    *
    * @return
    *   a warning message, if Jupyter isn't going to pick it
    */
  def checkVisibility(dirs: JupyterDirectories, kernelDir: Path): Option[String] = {
    val nl           = System.lineSeparator()
    val kernelId     = kernelDir.getFileName.toString
    val kernelsDir   = kernelDir.getParent
    val kernelsDirs  = dirs.kernelsDirs
    val kernelDirIdx = kernelsDirs.indexWhere(samePath(_, kernelsDir))
    if (kernelDirIdx < 0) {
      val hint = kernelsDirs.find(samePath(_, kernelsDir.resolve("kernels"))) match {
        case Some(dir) =>
          s"Did you mean to pass --jupyter-path $dir?"
        case None =>
          "Pass --jupyter-path with one of these directories to install the kernel there."
      }
      Some(
        s"Warning: ${dirs.jupyter} doesn't look for kernels in $kernelsDir, so Jupyter might " +
          s"not find this kernel. It looks for kernels in:" + nl +
          kernelsDirs.map("  " + _ + nl).mkString +
          hint
      )
    }
    else {
      // Jupyter picks the first kernel with a given id it finds
      val shadowingKernelDirs = kernelsDirs
        .take(kernelDirIdx)
        .map(_.resolve(kernelId))
        .filter(dir => Files.isRegularFile(dir.resolve("kernel.json")))
      shadowingKernelDirs.headOption.map { shadowingKernelDir =>
        s"Warning: another kernel with id $kernelId is installed in $shadowingKernelDir, which " +
          s"${dirs.jupyter} looks at before $kernelsDir, so Jupyter is going to use that other " +
          "kernel rather than this one. Remove that other kernel, pass --id to install this one " +
          "under a different id, or pass " +
          s"--jupyter-path ${shadowingKernelDir.getParent} --force to replace that other kernel."
      }
    }
  }

  def installOrError(
    defaultId: String,
    defaultDisplayName: String,
    language: String,
    options: Options,
    extraStartupClassPath: Seq[String],
    defaultLogoOpt: Option[URL] = None,
    connectionFileArgs: Seq[String] = defaultConnectionFileArgs,
    interruptMode: Option[String] = None
  ): Either[InstallException, Path] =
    installOrError(
      defaultId,
      defaultDisplayName,
      language,
      options,
      defaultLogoOpt,
      connectionFileArgs,
      interruptMode,
      Map.empty,
      extraStartupClassPath
    )

  def installOrError(
    defaultId: String,
    defaultDisplayName: String,
    language: String,
    options: Options,
    defaultLogoOpt: Option[URL],
    connectionFileArgs: Seq[String],
    interruptMode: Option[String],
    env: Map[String, String],
    extraStartupClassPath: Seq[String]
  ): Either[InstallException, Path] =
    installOrError(
      defaultId,
      defaultDisplayName,
      language,
      options,
      defaultLogoOpt,
      connectionFileArgs,
      interruptMode,
      env,
      extraStartupClassPath,
      Nil,
      None,
      Set.empty
    )

  def installOrError(
    defaultId: String,
    defaultDisplayName: String,
    language: String,
    options: Options,
    defaultLogoOpt: Option[URL],
    connectionFileArgs: Seq[String],
    interruptMode: Option[String],
    env: Map[String, String],
    extraStartupClassPath: Seq[String],
    javaOptions: Seq[String],
    metadata: Option[RawJson],
    extraInstallOnlyOptions: Set[String]
  ): Either[InstallException, Path] =
    try {
      val dir = install(
        defaultId,
        defaultDisplayName,
        language,
        options,
        defaultLogoOpt,
        connectionFileArgs,
        interruptMode,
        env,
        extraStartupClassPath,
        javaOptions,
        metadata,
        extraInstallOnlyOptions
      )
      Right(dir)
    }
    catch {
      case e: InstallException =>
        Left(e)
    }

}
