package almond.integration

import almond.testkit.Dsl._

/** Starts kernels with CurveZMQ keys in their connection file (transport encryption, JEP 145), and
  * talks to them with encrypted connections
  */
class KernelTestsCurve extends AlmondFunSuite {

  override def mightRetry = true

  private def curveLauncher(
    launcherType: KernelLauncher.LauncherType,
    registration: Boolean = false
  ): KernelLauncher =
    new KernelLauncher(launcherType, KernelLauncher.testScalaVersion) {
      override def kernelUseCurveEncryption  = true
      override def kernelUseRegistrationFile = registration
    }

  private def check(launcher: KernelLauncher)(implicit
    forceVerbose: AlmondFunSuite.ForceVerbose
  ): Unit =
    launcher.withKernel { implicit runner =>
      implicit val sessionId: SessionId = SessionId()
      runner.withSession() { implicit session =>
        execute("val n = 2", "n: Int = 2")
        execute("n + 1", "res2: Int = 3")
      }
    }

  test0("kernel") { implicit forceVerbose =>
    check(curveLauncher(KernelLauncher.LauncherType.Legacy))
  }

  // the launcher binds the ports first, then the actual kernel binds them again
  test0("two-step startup") { implicit forceVerbose =>
    check(curveLauncher(KernelLauncher.LauncherType.Jvm))
  }

  test0("registration file") { implicit forceVerbose =>
    check(curveLauncher(KernelLauncher.LauncherType.Legacy, registration = true))
  }

}
