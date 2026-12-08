package almond.integration

import almond.testkit.Dsl._

abstract class KernelTestsDefinitions extends AlmondFunSuite {

  def kernelLauncher: KernelLauncher

  override def mightRetry = true

  test0("almond modules from the local repository") { implicit forceVersion =>
    // The snapshot versions under test are also in the Maven snapshot repository: check the
    // kernel and its session use what we built, rather than what got published from there
    val localRepo = KernelLauncher.localRepoRoot.toNIO.toUri.toASCIIString
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      runner.withSession() { implicit session =>
        execute(
          // The API is in the session class path, the kernel implements it. A single
          // expression, as Ammonite would run the statements of a block as separate ones.
          s"""Seq(
             |  classOf[almond.api.JupyterApi].getProtectionDomain,
             |  kernel.getClass.getProtectionDomain
             |)
             |  .map(_.getCodeSource.getLocation.toURI)
             |  .filter { uri =>
             |    uri.getScheme != "file" ||
             |      !java.nio.file.Paths.get(uri)
             |        .startsWith(java.nio.file.Paths.get(java.net.URI.create("$localRepo")))
             |  }
             |  .mkString(", ")
             |""".stripMargin,
          "res1: String = \"\""
        )
      }
    }
  }

  test0("user class path") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.userClassPath(kernelLauncher.defaultScalaVersion)
    }
  }

  if (!scala.util.Properties.isWin)
    test0("interrupt via signal") { implicit forceVersion =>
      // Running the kernel on JDK >= 20, where Thread.stop isn't supported any more
      kernelLauncher.withKernelOnJava(21) { implicit runner =>
        implicit val sessionId: SessionId = SessionId()
        almond.integration.Tests.interruptViaSignal()
      }
    }

  test0("debugger") { implicit forceVersion =>
    // The debugger is only enabled by default from Java 17 on
    kernelLauncher.withKernelOnJava(17) { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.debugger()
    }
  }

  test0("debugger on Java 25") { implicit forceVersion =>
    // JDK 24 removed onjcmd, so the JDWP agent starts listening on demand via onthrow there (and
    // the debugger isn't enabled by default, Tests.debugger enables it)
    kernelLauncher.withKernelOnJava(25) { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.debugger()
    }
  }

  test0("interrupt ignored by user code") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.interruptIgnoredByUserCode()
    }
  }

  test0("jvm-repr") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.jvmRepr()
    }
  }

  test0("updatable display") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.updatableDisplay()
    }
  }

  test0("progress bar") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.progressBar()
    }
  }

  test0("clear output") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.clearOutput()
    }
  }

  test0("auto-update Future results upon completion") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.autoUpdateFutureUponCompletion(kernelLauncher.defaultScalaVersion)
    }
  }

  test0("auto-update Future results in background upon completion") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.autoUpdateFutureInBackgroundUponCompletion(
        kernelLauncher.defaultScalaVersion
      )
    }
  }

  test0("toree AddJar file") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.toreeAddJarFile(kernelLauncher.defaultScalaVersion, sameCell = false)
    }
  }

  test0("toree AddJar file same cell") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.toreeAddJarFile(kernelLauncher.defaultScalaVersion, sameCell = true)
    }
  }

  test0("toree AddJar URL") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.toreeAddJarURL(kernelLauncher.defaultScalaVersion, sameCell = false)
    }
  }

  test0("toree AddJar URL same cell") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.toreeAddJarURL(kernelLauncher.defaultScalaVersion, sameCell = true)
    }
  }

  test0("toree Html") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.toreeHtml()
    }
  }

  test0("toree AddJar custom protocol") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.toreeAddJarCustomProtocol(kernelLauncher.defaultScalaVersion)
    }
  }

  test0("toree custom cell magic") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.toreeCustomCellMagic()
    }
  }

  test0("compile only") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.compileOnly()
    }
  }

  if (kernelLauncher.defaultScalaVersion.startsWith("2."))
    test0("extra class path") { implicit forceVersion =>
      kernelLauncher.withKernel { implicit runner =>
        implicit val sessionId: SessionId = SessionId()
        almond.integration.Tests.extraCp(
          kernelLauncher.defaultScalaVersion,
          KernelLauncher.kernelShapelessVersion
        )
      }
    }

  test0("inspections") { implicit forceVersion =>
    // Scala 2 inspections rely on mtags, whose recent versions need Java 17
    kernelLauncher.withKernelOnJava(17) { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.inspections(kernelLauncher.defaultScalaVersion)
    }
  }

  if (kernelLauncher.defaultScalaVersion.startsWith("3."))
    test0("no missing reference messages") { implicit forceVersion =>
      kernelLauncher.withKernel { implicit runner =>
        implicit val sessionId: SessionId = SessionId()
        almond.integration.Tests.noMissingReferenceMessages()
      }
    }

  test0("compilation error") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.compilationError(kernelLauncher.defaultScalaVersion)
    }
  }

  test0("add dependency") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.addDependency(kernelLauncher.defaultScalaVersion)
    }
  }

  test0("add dependency with classifier") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.addDependencyWithClassifier(kernelLauncher.defaultScalaVersion)
    }
  }

  test0("add repository") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.addRepository(kernelLauncher.defaultScalaVersion)
    }
  }

  test0("import file") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.importFile(kernelLauncher.defaultScalaVersion)
    }
  }

  test0("add scalac option") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.addScalacOption(kernelLauncher.defaultScalaVersion)
    }
  }

  test0("completion") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.completion(kernelLauncher.defaultScalaVersion)
    }
  }

  test0("simple exception handler") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.exceptionHandler()
    }
  }

  test0("more exception handlers") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.moreExceptionHandlers()
    }
  }

  test0("jackson api") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.almondJackson(kernelLauncher.defaultScalaVersion)
    }
  }

  test0("custom wrapper name") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.customWrapperName()
    }
  }

  test0("jackson api") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.almondJackson(kernelLauncher.defaultScalaVersion)
    }
  }

  test0("package cells") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.packageCells(kernelLauncher.defaultScalaVersion)
    }
  }

  test0("custom package name") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.customPkgName()
    }
  }

  // Disabled in Scala 3 for now, as the output directory isn't
  // write-only there. That needs fixing in Ammonite.
  if (kernelLauncher.defaultScalaVersion.startsWith("2."))
    test0("output directory") { implicit forceVersion =>
      kernelLauncher.withKernel { implicit runner =>
        implicit val sessionId: SessionId = SessionId()
        almond.integration.Tests.outputDirectory()
      }
    }

  // Doesn't pass, might need fixing in Ammonite
  // test0("custom short package name") {
  //   kernelLauncher.withKernel { implicit runner =>
  //     implicit val sessionId: SessionId = SessionId()
  //     almond.integration.Tests.customShortPkgName()
  //   }
  // }

  test0("throwable getMessage throws") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.throwableGetMessageThrows(kernelLauncher.defaultScalaVersion)
    }
  }

  test0("throwable getStackTrace throws") { implicit forceVersion =>
    kernelLauncher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      almond.integration.Tests.throwableGetStackTraceThrows(kernelLauncher.defaultScalaVersion)
    }
  }
}
