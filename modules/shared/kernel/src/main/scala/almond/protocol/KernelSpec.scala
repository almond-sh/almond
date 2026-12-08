package almond.protocol

import com.github.plokhotnyuk.jsoniter_scala.core.JsonValueCodec
import com.github.plokhotnyuk.jsoniter_scala.macros.JsonCodecMaker

// See https://jupyter-client.readthedocs.io/en/latest/kernels.html#kernel-specs, and the schema of
// JEP 105 (https://github.com/jupyter/enhancement-proposals/tree/master/105-kernelspec-spec)

final case class KernelSpec(
  argv: List[String],
  display_name: String,
  language: String,
  // Version of the kernel protocol the kernel supports. Launchers only use the kernel startup
  // handshake of JEP 66 (registration socket) with kernels advertising 5.5 or later here.
  kernel_protocol_version: Option[String] = None,
  interrupt_mode: Option[String] = None,
  // ActualMap is used instead of Map[String, String] to work around a
  // jsoniter-scala Scala 3 macro issue that incorrectly serializes
  // Map[String, String] as an array of pairs (see issue #1499).
  env: ActualMap[String] = ActualMap(Map.empty),
  metadata: Option[RawJson] = None
)

object KernelSpec {
  private implicit val stringCodec: JsonValueCodec[String]                     = JsonCodecMaker.make
  private implicit val actualStringMapCodec: JsonValueCodec[ActualMap[String]] = ActualMap.codec

  implicit val codec: JsonValueCodec[KernelSpec] = JsonCodecMaker.make
}
