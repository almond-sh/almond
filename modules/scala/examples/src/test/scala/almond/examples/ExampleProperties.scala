package almond.examples

import coursier.jvm.{JavaHome, JvmCache}

object ExampleProperties {
  lazy val directory = {
    val pathStr = sys.props.getOrElse(
      "almond.examples.dir",
      sys.error("Expected almond.examples.dir to be set")
    )
    os.Path(pathStr)
  }
  lazy val outputDirectory = {
    val pathStr = sys.props.getOrElse(
      "almond.examples.output-dir",
      sys.error("Expected almond.examples.output-dir to be set")
    )
    os.Path(pathStr)
  }
  /** The cs command installing the kernel */
  lazy val csLauncher =
    sys.props.getOrElse(
      "almond.examples.cs-launcher",
      sys.error("Expected almond.examples.cs-launcher to be set")
    )
  /** Directory with the app descriptors of the repository, that cs gets the almond app from */
  lazy val appChannel = {
    val pathStr = sys.props.getOrElse(
      "almond.examples.app-channel",
      sys.error("Expected almond.examples.app-channel to be set")
    )
    os.Path(pathStr)
  }
  /** Version of the almond modules under test, in [[repoRoot]] */
  lazy val version =
    sys.props.getOrElse(
      "almond.examples.version",
      sys.error("Expected almond.examples.version to be set")
    )
  /** Whether the almond modules under test need the Maven snapshot repository */
  lazy val useMavenSnapshots =
    sys.props.get("almond.examples.maven-snapshots") match {
      case Some("true")  => true
      case Some("false") => false
      case Some(other) =>
        sys.error(s"Unrecognized almond.examples.maven-snapshots value '$other'")
      case None => sys.error("Expected almond.examples.maven-snapshots to be set")
    }
  lazy val repoRoot = {
    val pathStr = sys.props.getOrElse(
      "almond.examples.repo-root",
      sys.error("Expected almond.examples.repo-root to be set")
    )
    os.Path(pathStr)
  }
  lazy val uv = {
    val pathStr = sys.props.getOrElse(
      "almond.examples.uv",
      sys.error("Expected almond.examples.uv to be set")
    )
    os.Path(pathStr)
  }
  lazy val scalaVersion =
    sys.props.getOrElse(
      "almond.examples.scala-version",
      sys.error("Expected almond.examples.scala-version to be set")
    )
  lazy val referenceScalaVersion =
    sys.props.getOrElse(
      "almond.examples.reference-scala-version",
      sys.error("Expected almond.examples.reference-scala-version to be set")
    )
  lazy val jupyterPath = {
    val pathStr = sys.props.getOrElse(
      "almond.examples.jupyter-path",
      sys.error("Expected almond.examples.jupyter-path to be set")
    )
    os.Path(pathStr)
  }

  /** Environment variables making the JVM the kernel runs on the default one: the build passes
    * its coursier id, and we download it to the coursier cache if needed.
    */
  lazy val jvmEnv: Map[String, String] = {
    val id = sys.props.getOrElse(
      "almond.examples.jvm",
      sys.error("Expected almond.examples.jvm to be set")
    )
    val jvmCache = JvmCache().withDefaultIndex
    JavaHome().withCache(jvmCache)
      .environmentFor(id)
      .unsafeRun()(using jvmCache.archiveCache.cache.ec)
      .transientUpdates()
      .toMap
  }
}
