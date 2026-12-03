package almond

import java.util.concurrent.atomic.AtomicBoolean

import almond.api.JupyterApi
import almond.api.internal.UpdatableFutures
import almond.interpreter.api.DisplayData
import almond.protocol.VariableInspector.{IVariable, iVariableListCodec}
import com.github.plokhotnyuk.jsoniter_scala.core.writeToString
import pprint.{PPrinter, TPrint, TPrintColors}

import scala.collection.mutable
import scala.reflect.{ClassTag, classTag}

trait VariableInspectorApiImpl extends JupyterApi {

  import VariableInspectorApiImpl._

  protected def variableInspectorImplPPrinter(): PPrinter
  protected def allowVariableInspector: Option[Boolean]

  private var variableTrackingEnabled = new AtomicBoolean(allowVariableInspector.getOrElse(false))
  // Latest declaration of each name, in the order of these latest declarations.
  // Guarded by itself.
  private val variables = new mutable.LinkedHashMap[String, Variable[_]]

  protected def declareVariable[T](
    name: String,
    value: => T,
    strValueOpt: Option[String]
  )(implicit
    tprint: TPrint[T],
    tcolors: TPrintColors,
    classTagT: ClassTag[T]
  ): Unit =
    if (variableInspectorEnabled() && classTagT != classTag[Unit]) {
      // Values are only pretty-printed when the variables are listed, in variableInspectorDictList
      val variable = Variable(name, () => strValueOpt.toLeft(value), tprint)
      variables.synchronized {
        // removing first, so that a re-declared name moves to the end
        variables.remove(name)
        variables.put(name, variable)
      }
    }

  protected def variableInspectorEnabled(): Boolean =
    variableTrackingEnabled.get()

  protected def variableInspectorInit(): Unit =
    if (allowVariableInspector.forall(identity))
      variableTrackingEnabled.set(true)

  protected def variableInspectorDictList(): Unit = {
    val pprinter = PPrinter.BlackWhite.copy(
      defaultWidth = 60,
      defaultHeight = 1,
      additionalHandlers = variableInspectorImplPPrinter().additionalHandlers
    )
    val retainedVariables = variables.synchronized(variables.values.toList)
    val list = UpdatableFutures.withoutPlaceholders {
      retainedVariables.map(_.iVariable(pprinter))
    }
    val str = writeToString(list)(iVariableListCodec)
    publish.display(DisplayData.text(str))
  }
}

private object VariableInspectorApiImpl {

  private final case class Variable[T](
    name: String,
    value: () => Either[String, T],
    tprint: TPrint[T]
  ) {
    def iVariable(pprinter: PPrinter): IVariable =
      IVariable(
        varName = name,
        varSize = "",
        varShape = "",
        varContent =
          value() match {
            case Left(str) => str
            case Right(t) =>
              pprinter
                .tokenize(
                  t,
                  height = 5,
                  width = 25
                )
                .map(_.render)
                .mkString
                .replaceAll(java.util.regex.Pattern.quote("(") + "\r?\n\\s+", "(")
                .replaceAll("\r?\n\\s+", " ")
                .replaceAll("\r?\n", " ")
          },
        varType = tprint.render(TPrintColors.BlackWhite).render,
        isMatrix = false,
        isWidget = None
      )
  }
}
