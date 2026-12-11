package almondbuild

object Versions {
  // Our Ammonite fork. Pinning a snapshot of it works too, as long as it is a specific build: a
  // timestamped version like 3.2.1-20261209.221708-2, rather than 3.2.1-SNAPSHOT that resolves to
  // whatever was last published (see AlmondRepositories)
  def ammonite      = "3.2.0"
  def caseApp       = "2.1.1"
  def coursier      = "2.1.27"
  def jsoniterScala = "2.13.5"
  def devJvm        = "21" // JVM the dev.jupyter* commands run the kernel with
  def scalafmt      = "3.9.6"
  def scalafmtJava8 = "3.7.15"
  def uv            = "0.13.14"
}
