package almond

import coursierapi.Module
import utest._

object OptionsTests extends TestSuite {

  // binary version of the Scala version we're built with, like 2.13 or 3
  private val sbv = {
    val sv = almond.internal.Constants.actualScalaVersion
    if (sv.startsWith("2.")) sv.split('.').take(2).mkString(".")
    else sv.split('.').head
  }

  val tests = Tests {

    test("auto-dependency Scala suffix") {
      val map = Options(
        autoDependency = List("org::trigger=>org::added:2.0"),
        defaultAutoDependencies = false
      ).autoDependencyMap()
      val expected = Map(
        Module.of("org", s"trigger_$sbv") -> Seq(s"org:added_$sbv:2.0")
      )
      val res = map.map {
        case (k, v) =>
          k -> v.map(d => s"${d.getModule.getOrganization}:${d.getModule.getName}:${d.getVersion}")
      }
      assert(res == expected)
    }

    test("auto-version Scala suffix") {
      val map = Options(
        autoVersion = List("org::foo:1.0"),
        defaultAutoVersions = false
      ).autoVersionsMap()
      val expected = Map(Module.of("org", s"foo_$sbv") -> "1.0")
      assert(map == expected)
    }

    test("auto-version of almond-spark follows --default-almond-spark-version") {
      val map = Options(defaultAlmondSparkVersion = Some("1.2.3")).autoVersionsMap()
      val res = map.get(Module.of("sh.almond", s"almond-spark_$sbv"))
      assert(res == Some("1.2.3"))
    }

    test("snapshot repository") {
      test("added for snapshot auto-dependencies") {
        val repos = Options(
          extraRepository = List("https://repo.example.com/maven2"),
          defaultAlmondScalapyVersion = Some("0.15.1-20261204.182046-27"),
          defaultAlmondSparkVersion = Some("1.0.0")
        ).extraRepositories()
        assert(repos == Seq("https://repo.example.com/maven2", "central:maven-snapshots"))
      }
      test("added for -SNAPSHOT auto-versions") {
        val repos = Options(
          defaultAutoDependencies = false,
          defaultAutoVersions = false,
          autoVersion = List("org::foo:1.0-SNAPSHOT")
        ).extraRepositories()
        assert(repos == Seq("central:maven-snapshots"))
      }
      test("not added for releases") {
        val repos = Options(
          defaultAutoDependencies = false,
          defaultAutoVersions = false,
          autoDependency = List("org::trigger=>org::added:2.0"),
          autoVersion = List("org::foo:1.0")
        ).extraRepositories()
        assert(repos.isEmpty)
      }
      test("not added twice") {
        val repos = Options(
          extraRepository = List("central:maven-snapshots"),
          defaultAlmondScalapyVersion = Some("0.15.1-SNAPSHOT")
        ).extraRepositories()
        assert(repos == Seq("central:maven-snapshots"))
      }
      test("parsed by the kernel") {
        val res = Execute.parseRepository(Options.mavenSnapshots)
        assert(res.isRight)
        val repo = res.toOption.get.toString
        assert(repo.contains("central.sonatype.com/repository/maven-snapshots"))
      }
    }

    test("malformed force property") {
      val ex = assertThrows[RuntimeException] {
        Options(forceProperty = List("foo")).forceProperties()
      }
      assert(ex.getMessage == "Malformed --force-property argument 'foo' (expected key=value)")
    }

    test("malformed link") {
      val ex = assertThrows[RuntimeException] {
        Options(link = List("https://foo.com")).extraLinks()
      }
      assert(
        ex.getMessage == "Malformed --link argument 'https://foo.com' (expected url|description)"
      )
    }
  }
}
