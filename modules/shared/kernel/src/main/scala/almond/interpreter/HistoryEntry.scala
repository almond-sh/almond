package almond.interpreter

import almond.protocol.History

import java.util.regex.Pattern

import scala.collection.mutable

final case class HistoryEntry(
  session: Int,
  line: Int,
  raw: String,
  transformed: String,
  output: Option[String] = None
)

object HistoryEntry {

  def apply(session: Int, line: Int, code: String): HistoryEntry =
    HistoryEntry(session, line, raw = code, transformed = code, output = None)

  /** Builds a [[History.Reply]] from chronological history entries according to `request`. */
  def reply(
    entries: Seq[HistoryEntry],
    request: History.Request,
    currentSession: Int = 1
  ): History.Reply = {
    def inputOf(entry: HistoryEntry): String =
      if (request.raw) entry.raw else entry.transformed

    val selected: Seq[HistoryEntry] =
      request.hist_access_type match {
        case History.AccessType.Tail =>
          val n = request.n.getOrElse(10)
          if (n <= 0) Nil
          else entries.takeRight(n)

        case History.AccessType.Range =>
          val rawSession    = request.session.getOrElse(0)
          val targetSession = if (rawSession <= 0) currentSession + rawSession else rawSession
          val start         = request.start.getOrElse(1)
          entries.filter { entry =>
            entry.session == targetSession &&
            entry.line >= start &&
            request.stop.forall(entry.line < _)
          }

        case History.AccessType.Search =>
          val pattern  = globToPattern(request.pattern.getOrElse("*"))
          val matching = entries.filter(e => pattern.matcher(inputOf(e)).matches())
          if (request.unique) {
            val seen = mutable.HashSet.empty[String]
            val rev  = matching.reverseIterator.filter(e => seen.add(inputOf(e)))
            request.n match {
              case Some(n) if n <= 0 => Nil
              case Some(n)           => rev.take(n).toVector.reverse
              case None              => rev.toVector.reverse
            }
          }
          else
            request.n match {
              case Some(n) if n <= 0 => Nil
              case Some(n)           => matching.takeRight(n)
              case None              => matching
            }
      }

    if (request.output)
      History.Reply.WithOutput(
        selected.map(e => (e.session, e.line, (inputOf(e), e.output.getOrElse("")))).toList
      )
    else
      History.Reply.Simple(
        selected.map(e => (e.session, e.line, inputOf(e))).toList
      )
  }

  private[almond] def globToPattern(glob: String): Pattern = {
    val sb = new StringBuilder
    var i  = 0
    while (i < glob.length) {
      glob.charAt(i) match {
        case '*' => sb.append(".*")
        case '?' => sb.append('.')
        case c =>
          if ("\\.[]{}()+-^$|".indexOf(c) >= 0)
            sb.append('\\')
          sb.append(c)
      }
      i += 1
    }
    Pattern.compile(sb.toString, Pattern.DOTALL)
  }

}
