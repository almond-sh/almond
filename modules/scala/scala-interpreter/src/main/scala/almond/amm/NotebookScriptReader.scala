package almond.amm

import almond.protocol.RawJson
import ammonite.runtime.ScriptReader
import com.github.plokhotnyuk.jsoniter_scala.core._
import com.github.plokhotnyuk.jsoniter_scala.macros.JsonCodecMaker

import scala.util.Try
import scala.util.control.NonFatal

/** Reads Jupyter notebooks (`.ipynb` files) as Ammonite scripts, so that `//> using script`,
  * `import $file`, and `import $exec` can load them
  *
  * Each code cell of a notebook gets its own script block (blocks are separated by `@` lines), so
  * that, like in the notebook, cells can define again something a former cell defined. The using
  * directives at the beginning of each cell are moved at the beginning of the script, where
  * Ammonite reads them (their lines are left blank in their cell).
  */
object NotebookScriptReader extends ScriptReader {

  def extension: String = ".ipynb"

  def read(path: os.Path): Either[String, String] =
    for {
      content <-
        try Right(os.read.bytes(path))
        catch {
          case NonFatal(e) => Left(s"Error reading $path: $e")
        }
      cells <- codeCells(content).left.map(err => s"Error parsing notebook $path: $err")
    } yield
      // Like the reader of .sc files, use the new lines of the OS: Ammonite expects these when
      // splitting scripts into blocks (on Windows, it loses the first character of blocks
      // starting with a comment otherwise)
      ammonite.util.Util.normalizeNewlines(code(cells))

  /** The content of the code cells of a notebook */
  def codeCells(notebook: Array[Byte]): Either[String, Seq[String]] =
    for {
      nb <- Try(readFromArray(notebook)(notebookCodec))
        .toEither
        .left.map(_.getMessage)
      sources <- {
        val maybeSources = nb.cells.filter(_.cell_type == "code").map { cell =>
          cell.source.fold[Either[String, String]](Right(""))(cellSource)
        }
        maybeSources.collectFirst { case Left(err) => err }.toLeft(maybeSources.collect {
          case Right(source) => source
        })
      }
    } yield sources

  /** The code of the script made of notebook cells */
  def code(cells: Seq[String]): String = {
    val split = cells
      .map(_.replace("\r\n", "\n"))
      .filter(_.trim.nonEmpty)
      .map(splitDirectives)
    val directives = split.flatMap(_._1)
    val bodies     = split.map(_._2.stripSuffix("\n")).filter(_.trim.nonEmpty)
    directives.map(_ + "\n").mkString + bodies.mkString("", "\n@\n", "\n")
  }

  /** The using directives at the beginning of a cell, and the cell with their lines left blank
    *
    * Like Ammonite, this only looks for directives before any code: they can only be preceded by
    * other directives, comments, and blank lines.
    */
  private def splitDirectives(cell: String): (Seq[String], String) = {
    val lines = cell.split("\n", -1).toVector
    val headerLength = lines.takeWhile { line =>
      val trimmed = line.trim
      trimmed.isEmpty || trimmed.startsWith("//")
    }.length
    val (header, rest) = lines.splitAt(headerLength)
    val directives     = header.filter(_.trim.startsWith("//>"))
    val newHeader      = header.map(line => if (line.trim.startsWith("//>")) "" else line)
    (directives, (newHeader ++ rest).mkString("\n"))
  }

  // cell sources are either a string, or an array of strings (usually one per line, each ending
  // with a new line but the last)
  private def cellSource(source: RawJson): Either[String, String] =
    Try(readFromArray(source.value)(stringCodec))
      .orElse(Try(readFromArray(source.value)(stringsCodec).mkString))
      .toEither
      .left.map(_ => s"Malformed cell source: $source")

  private final case class Cell(
    cell_type: String = "",
    source: Option[RawJson] = None
  )
  private final case class Notebook(
    cells: List[Cell] = Nil
  )

  private lazy val notebookCodec: JsonValueCodec[Notebook]    = JsonCodecMaker.make
  private lazy val stringCodec: JsonValueCodec[String]        = JsonCodecMaker.make
  private lazy val stringsCodec: JsonValueCodec[List[String]] = JsonCodecMaker.make
}
