package almond.api.internal

/** Allows to turn off the rendering of futures as auto-updated placeholders
  *
  * When background variable updates are enabled, the kernel pretty-printer renders futures as
  * placeholders, that get replaced by the future result upon completion. These placeholders only
  * get replaced in cell results though. Elsewhere (like in `PrettyPrint` or in the variable
  * inspector), futures should be pretty-printed as-is, which [[withoutPlaceholders]] allows.
  */
object UpdatableFutures {

  private val disabled = new ThreadLocal[java.lang.Boolean] {
    override def initialValue(): java.lang.Boolean = false
  }

  /** Whether futures can be rendered as auto-updated placeholders from the current thread */
  def placeholdersEnabled: Boolean =
    !disabled.get()

  /** Runs `f` with the rendering of futures as auto-updated placeholders turned off on the current
    * thread
    *
    * `f` should pretty-print values eagerly (not return lazy iterators).
    */
  def withoutPlaceholders[T](f: => T): T = {
    val previous = disabled.get()
    disabled.set(true)
    try f
    finally disabled.set(previous)
  }
}
