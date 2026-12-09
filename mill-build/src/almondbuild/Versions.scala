package almondbuild

object Versions {
  // Snapshot of our Ammonite fork, pinned to a specific build of it: a timestamped version,
  // rather than 3.1.1-SNAPSHOT that resolves to whatever was last published
  def ammonite = "3.1.1-20261209.000555-49"
  // Same snapshot build as ammonite above, but snapshot build numbers are per module, and
  // ammonite-directives was added to the fork later than the other modules
  def ammoniteDirectives = "3.1.1-20261209.000555-16"
  // Same, for ammonite-debugger, added to the fork later still
  def ammoniteDebugger = "3.1.1-20261209.000555-12"
  def caseApp          = "2.1.1"
  def coursier         = "2.1.27"
  def jsoniterScala    = "2.13.5"
  // GitHub release of Plasmon whose native launcher kernels use by default with --lsp, and whether
  // its launchers get updated (like those of the nightly release), so that coursier checks for
  // updates once its cached ones get older than its TTL
  def plasmonTag         = "nightly"
  def plasmonTagChanging = true
  def devJvm             = "21" // JVM the dev.jupyter* commands run the kernel with
  def scalafmt           = "3.9.6"
  def scalafmtJava8      = "3.7.15"
  def uv                 = "0.13.13"
}
