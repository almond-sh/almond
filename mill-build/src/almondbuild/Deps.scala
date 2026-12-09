package almondbuild

import mill.*
import mill.api.*
import mill.scalalib.*

object Deps {

  implicit class DepOps(private val dep: Dep) {
    def applyBinaryVersion213_3(scalaVersion: String): Dep =
      dep.cross match {
        case cross: CrossVersion.Binary
            if scalaVersion.startsWith("3.") || scalaVersion.startsWith("2.13.") =>
          val compatSuffix =
            if (scalaVersion.startsWith("3.")) "_3"
            else "_" + scalaVersion.split('.').take(2).mkString(".")
          dep.copy(cross =
            CrossVersion.Constant(value = compatSuffix, platformed = dep.cross.platformed)
          )
        case _ => dep
      }
    def withDottyCompat(scalaVersion: String): Dep =
      dep.cross match {
        case cross: CrossVersion.Binary if scalaVersion.startsWith("3.") =>
          dep.copy(cross =
            CrossVersion.Constant(value = "_2.13", platformed = dep.cross.platformed)
          )
        case _ => dep
      }
  }

  // Lives in its own repository (https://github.com/almond-sh/almond-scalapy) since 0.15.0. The
  // kernel adds it automatically, with this version by default, when ScalaPy is loaded.
  def almondScalapy = mvn"sh.almond::almond-scalapy:0.15.1-20261204.182046-27"
  // The ScalaPy version `//> using python` loads by default (not a dependency of ours)
  def scalapy = mvn"dev.scalapy::scalapy-core:0.5.3"
  // Lives in its own repository (https://github.com/almond-sh/almond-jackson) since 0.15.0. The
  // kernel picks this version for it by default, when users load it with the `_` version.
  def almondJackson = mvn"sh.almond::json-api-jackson:0.15.0"

  // All the modules of our Ammonite fork that we get, including those we only depend on
  // transitively
  def ammoniteModules =
    Seq(
      "ammonite-util",
      "ammonite-terminal",
      "ammonite-repl-api",
      "ammonite-repl",
      "ammonite-compiler"
    )
      .map(name => mvn"sh.almond.ammonite::$name:${Versions.ammonite}") ++
      Seq(ammoniteDirectives, ammoniteDebugger)

  /** The empty module that Guava depends on, so that it evicts the standalone `listenablefuture`
    * artifacts, whose classes Guava ships. It has no sources JAR, so that installing the kernel
    * with `cs launch`, that fetches sources (see `app/almond.json`), prints errors about it. Guava
    * comes from Ammonite (via scala-cli-bsp, bsp4j, lsp4j) and mtags.
    */
  private def guavaListenableFuture = ("com.google.guava", "listenablefuture")

  def ammoniteCompiler = mvn"sh.almond.ammonite::ammonite-compiler:${Versions.ammonite}"
  // the parser of using directives, that depends on nothing but the Scala standard library
  def ammoniteDirectives =
    mvn"sh.almond.ammonite::ammonite-directives:${Versions.ammoniteDirectives}"
  // the debugger support (JDWP, DAP client, scala-debug-adapter loader) the kernel builds on
  def ammoniteDebugger =
    mvn"sh.almond.ammonite::ammonite-debugger:${Versions.ammoniteDebugger}"
  def ammoniteRepl =
    mvn"sh.almond.ammonite::ammonite-repl:${Versions.ammonite}"
      .exclude(("org.scalameta", "semanticdb-shared_*"))
      .exclude(guavaListenableFuture)
  def ammoniteReplApi    = mvn"sh.almond.ammonite::ammonite-repl-api:${Versions.ammonite}"
  def ammoniteSpark      = mvn"sh.almond::ammonite-spark:0.14.0-RC8"
  def caseAppAnnotations = mvn"com.github.alexarchambault::case-app-annotations:${Versions.caseApp}"
  def caseApp            = mvn"com.github.alexarchambault::case-app:${Versions.caseApp}"
  def classPathUtil      = mvn"io.get-coursier::class-path-util:0.1.4"
  def collectionCompat   = mvn"org.scala-lang.modules::scala-collection-compat:2.14.0"
  // Version of the cs launcher the integration tests drive, on all platforms
  def csVersion           = Versions.coursier
  def coursierApi         = mvn"io.get-coursier:interface:1.0.31"
  def coursierLauncher    = mvn"io.get-coursier:coursier-launcher_2.13:${Versions.coursier}"
  def coursierExec        = mvn"io.get-coursier:coursier-exec:${Versions.coursier}"
  def coursierJvm         = mvn"io.get-coursier:coursier-jvm_2.13:${Versions.coursier}"
  def coursierPaths       = mvn"io.get-coursier:coursier-paths:${Versions.coursier}"
  def coursierVersions    = mvn"io.get-coursier::versions:0.7.0"
  def dependency          = mvn"io.get-coursier::dependency:0.3.4"
  def dependencyInterface = mvn"io.get-coursier::dependency-interface:0.3.4"
  def expecty             = mvn"com.eed3si9n.expecty::expecty:0.17.1"
  def fansi               = mvn"com.lihaoyi::fansi:0.5.1"
  def fs2                 = mvn"co.fs2::fs2-core:3.16.0"
  def jansi               = mvn"org.fusesource.jansi:jansi:2.4.3"
  def jeromq              = mvn"org.zeromq:jeromq:0.5.4"
  def jna                 = mvn"net.java.dev.jna:jna:5.19.1" // same as coursier-exec's
  def junitInterface      = mvn"com.github.sbt:junit-interface:0.13.3"
  def jsoniterScalaCore =
    mvn"com.github.plokhotnyuk.jsoniter-scala::jsoniter-scala-core:${Versions.jsoniterScala}"
  def jsoniterScalaMacros =
    mvn"com.github.plokhotnyuk.jsoniter-scala::jsoniter-scala-macros:${Versions.jsoniterScala}"
  // same version as the one mtags depends on
  def lsp4j = mvn"org.eclipse.lsp4j:org.eclipse.lsp4j:0.24.0"
  def mdoc  = mvn"org.scalameta::mdoc:2.10.0"
  // mtags is cross-published for full Scala versions, but only for the latest ones of each
  // binary version, while the modules we publish are built with the oldest full Scala version
  // we support (2.12.8, 2.13.3, …). For those, we depend on the mtags of the oldest full Scala
  // version it is published for: like scalac itself, it then runs alongside whichever full Scala
  // version the kernel is launched with, and the compiler internals it uses have been stable
  // enough across patch versions for that to work.
  def mtagsVersion = "1.6.3"
  def mtags(sv: String) = {
    val oldestMtagsScalaVersion =
      if (sv.startsWith("2.12.")) "2.12.17"
      else if (sv.startsWith("2.13.")) "2.13.14"
      else sv
    val mtagsScalaVersion =
      if (coursier.version.Version(sv) < coursier.version.Version(oldestMtagsScalaVersion))
        oldestMtagsScalaVersion
      else sv
    mvn"org.scalameta:mtags_$mtagsScalaVersion:$mtagsVersion"
      .exclude(guavaListenableFuture)
  }
  def munit                    = mvn"org.scalameta::munit:1.3.6"
  def osLib                    = mvn"com.lihaoyi::os-lib:0.11.10"
  def pprint                   = mvn"com.lihaoyi::pprint:0.9.6"
  def scalafmtDynamic          = mvn"org.scalameta::scalafmt-dynamic:${Versions.scalafmt}"
  def scalaparse               = mvn"com.lihaoyi::scalaparse:3.1.1"
  def scalaReflect(sv: String) = mvn"org.scala-lang:scala-reflect:$sv"
  // Version of the Scala CLI launcher some integration tests run
  def scalaCliVersion = "1.19.0"
  // Ammonite modules are cross-published for binary Scala versions only, and pull the Scala
  // compiler of the oldest Scala version of their binary version. Depending on the compiler
  // explicitly ensures we get the one of the Scala version we're built with, both here and
  // in the POMs we publish.
  def scalaCompiler(sv: String) =
    if (sv.startsWith("2.")) mvn"org.scala-lang:scala-compiler:$sv"
    else mvn"org.scala-lang::scala3-compiler:$sv"
  def scalaRx   = mvn"com.lihaoyi::scalarx:0.4.3"
  def scalatags = mvn"com.lihaoyi::scalatags:0.13.1"
  def slf4jNop  = mvn"org.slf4j:slf4j-nop:1.7.36"
  def testUtil  = mvn"io.github.alexarchambault::test-util:0.1.7"
  // same version as our Ammonite fork, to avoid bin compat issues
  def upickle = mvn"com.lihaoyi::upickle:4.4.3"
  def utest   = mvn"com.lihaoyi::utest:0.9.5"
}
