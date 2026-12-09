package almondbuild

import com.github.lolgab.mill.mima.*
import coursier.version.Version
import mill.*
import mill.api.*

object Mima extends ExternalModule {
  private def stable(ver: String): Boolean =
    ver.exists(c => c != '0' && c != '.') &&
    ver
      .replace("-RC", "-")
      .forall(c => c == '.' || c == '-' || c.isDigit)

  // 0.16.0 removed the APIs deprecated until then, so we only check binary compatibility with
  // the releases from it on
  private def firstVersion = Version("0.16.0")

  def binaryCompatibilityVersions: T[Seq[String]] = Task.Input {
    os.proc("git", "tag", "--merged", "HEAD^")
      .call()
      .out
      .lines()
      .iterator
      .map(_.trim)
      .filter(_.startsWith("v"))
      .map(_.stripPrefix("v"))
      .filter(stable)
      .filter(v => Version(v) >= firstVersion)
      .toVector
  }

  lazy val millDiscover: Discover = Discover[this.type]
}
