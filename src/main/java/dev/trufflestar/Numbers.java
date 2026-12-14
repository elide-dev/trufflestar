package dev.trufflestar;

import static dev.trufflestar.Values.checkSize;
import static dev.trufflestar.Values.type;

import com.oracle.graal.python.pegparser.sst.OperatorTy;
import com.oracle.graal.python.pegparser.sst.UnaryOpTy;
import com.oracle.truffle.api.nodes.Node;
import java.math.BigInteger;

/** Integer conversions and arithmetic for the value dispatch boundary. */
final class Numbers {
  private Numbers() {}

  static int integer(Object value, Node at) {
    if (value instanceof BigInteger i && i.bitLength() <= 31) return i.intValue();
    throw new StarException("expected a 32-bit integer", at);
  }

  static Object unary(UnaryOpTy op, Object x, Node at) {
    if (!(x instanceof BigInteger i)) throw new StarException("expected int, got " + type(x), at);
    return switch (op) {
      case USub -> i.negate();
      case UAdd -> i;
      case Invert -> i.not();
      default -> throw new StarException("unsupported unary operation " + op, at);
    };
  }

  static BigInteger binary(OperatorTy op, BigInteger a, BigInteger b, Node at) {
    return switch (op) {
      case Add -> a.add(b);
      case Sub -> a.subtract(b);
      case Mult -> {
        checkSize((long) a.bitLength() + b.bitLength(), at);
        yield a.multiply(b);
      }
      case Mod, FloorDiv -> {
        if (b.signum() == 0) throw new StarException("division by zero", at);
        // BigInteger truncates toward zero. Starlark rounds the quotient down.
        var qr = a.divideAndRemainder(b);
        boolean adjust = qr[1].signum() != 0 && a.signum() != b.signum();
        if (op == OperatorTy.Mod) yield adjust ? qr[1].add(b) : qr[1];
        yield adjust ? qr[0].subtract(BigInteger.ONE) : qr[0];
      }
      case BitOr -> a.or(b);
      case BitAnd -> a.and(b);
      case BitXor -> a.xor(b);
      case LShift, RShift -> {
        int n = integer(b, at);
        if (n < 0 || (op == OperatorTy.LShift && n >= 512))
          throw new StarException("invalid shift count", at);
        yield op == OperatorTy.LShift ? a.shiftLeft(n) : a.shiftRight(n);
      }
      default -> throw new StarException("unsupported integer operation " + op, at);
    };
  }
}
