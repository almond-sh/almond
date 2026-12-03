package almond.launcher

import com.sun.jna.{Library, Native}
import com.sun.jna.ptr.IntByReference

import java.nio.{ByteBuffer, ByteOrder}

/** Helpers to find the file descriptors of sockets, on Linux and macOS
  *
  * The JDK doesn't give access to the descriptors of its channels (short of `--add-opens`), so we
  * find those by listing the descriptors of the current process, and checking the address of
  * sockets via JNA.
  */
private object SocketDescriptors {

  private trait LibC extends Library {
    def getsockname(fd: Int, addr: Array[Byte], addrLen: IntByReference): Int
    def getpeername(fd: Int, addr: Array[Byte], addrLen: IntByReference): Int
  }

  private lazy val libc = Native.load("c", classOf[LibC])

  private def isMac  = scala.util.Properties.isMac
  private def afInet = 2
  private def afInet6 =
    if (isMac) 30 else 10

  /** The file descriptors currently open in the current process */
  def open(): Set[Int] = {
    val dir = if (isMac) os.root / "dev" / "fd" else os.root / "proc" / "self" / "fd"
    // the descriptor used to list dir is in the listing, but is closed right after
    os.list(dir).flatMap(_.last.toIntOption).toSet
  }

  /** The local port of an IPv4 / IPv6 socket that isn't connected, if `fd` is one */
  def unconnectedPort(fd: Int): Option[Int] = {
    val addr    = new Array[Byte](128)
    val addrLen = new IntByReference(addr.length)
    val isInet = libc.getsockname(fd, addr, addrLen) == 0 && addrLen.getValue >= 4 && {
      // sa_family is a byte after sa_len on macOS, a 16-bit integer on Linux
      val family =
        if (isMac) addr(1) & 0xff
        else ByteBuffer.wrap(addr, 0, 2).order(ByteOrder.nativeOrder()).getShort & 0xffff
      family == afInet || family == afInet6
    }
    def connected = {
      val peer    = new Array[Byte](128)
      val peerLen = new IntByReference(peer.length)
      libc.getpeername(fd, peer, peerLen) == 0
    }
    // sin_port and sin6_port are right after the family, in network byte order
    if (isInet && !connected) Some(((addr(2) & 0xff) << 8) | (addr(3) & 0xff))
    else None
  }
}
