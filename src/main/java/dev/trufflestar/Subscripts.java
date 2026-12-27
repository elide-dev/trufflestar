package dev.trufflestar;

import com.oracle.graal.python.pegparser.sst.ExprTy;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.source.SourceSection;
import dev.trufflestar.StarlarkEngine.Tuple;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

final class Subscripts {
  private Subscripts() {}

  static Expression lower(Lowering lowering, SourceSection source, ExprTy.Subscript subscript) {
    if (subscript.slice instanceof ExprTy.Slice slice) {
      return new Slice(
          source,
          lowering.expression(subscript.value),
          bound(lowering, slice.lower),
          bound(lowering, slice.upper),
          bound(lowering, slice.step));
    }
    return new Index(
        source, lowering.expression(subscript.value), lowering.expression(subscript.slice));
  }

  private static Expression bound(Lowering lowering, ExprTy expression) {
    return expression == null ? null : lowering.expression(expression);
  }

  private static final class Index extends Expression {
    @Child private Expression receiver;
    @Child private Expression index;

    Index(SourceSection source, Expression receiver, Expression index) {
      super(source);
      this.receiver = receiver;
      this.index = index;
    }

    @Override
    Object execute(VirtualFrame frame) {
      return Values.index(receiver.execute(frame), index.execute(frame), this);
    }
  }

  private static final class Slice extends Expression {
    @Child private Expression receiver;
    @Child private Expression start;
    @Child private Expression stop;
    @Child private Expression step;

    Slice(
        SourceSection source,
        Expression receiver,
        Expression start,
        Expression stop,
        Expression step) {
      super(source);
      this.receiver = receiver;
      this.start = start;
      this.stop = stop;
      this.step = step;
    }

    @Override
    Object execute(VirtualFrame frame) {
      return slice(
          receiver.execute(frame),
          start == null ? Values.NONE : start.execute(frame),
          stop == null ? Values.NONE : stop.execute(frame),
          step == null ? Values.NONE : step.execute(frame),
          this);
    }
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  private static Object slice(Object receiver, Object start, Object stop, Object stride, Node at) {
    int size;
    if (receiver instanceof String string) size = string.length();
    else if (receiver instanceof Sequences.Range range) size = range.size();
    else if (receiver instanceof Tuple tuple) size = tuple.items().size();
    else if (receiver instanceof List<?> list) size = list.size();
    else throw new StarException("invalid slice operand: " + Values.type(receiver), at);

    int step = Values.isNone(stride) ? 1 : integer(stride, "slice step", at);
    if (step == 0) throw new StarException("slice step cannot be zero", at);

    boolean reverse = step < 0;
    int least = reverse ? -1 : 0;
    int greatest = size + least;
    int first =
        Values.isNone(start)
            ? (reverse ? greatest : least)
            : clip(integer(start, "start index", at), size, least, greatest);
    int end =
        Values.isNone(stop)
            ? (reverse ? least : greatest)
            : clip(integer(stop, "stop index", at), size, least, greatest);
    if (receiver instanceof Sequences.Range range) {
      // Bazel represents a sliced range with transformed endpoints, even when empty.
      if (reverse) {
        if (!Values.isNone(stop)) {
          int index = integer(stop, "stop index", at);
          end = index < 0 ? Math.max(-1, index + size) : index;
        }
        first = Math.max(first, end);
      } else {
        end = Math.max(first, end);
      }
      long product = (long) step * range.step();
      if (product != (int) product) {
        end = first + Long.signum((long) end - first);
        product = Math.clamp(product, Integer.MIN_VALUE, Integer.MAX_VALUE);
      }
      return Sequences.Range.of(
          range.start() + first * range.step(),
          range.start() + end * range.step(),
          (int) product,
          at);
    }
    int count = (int) Math.max(0, Math.ceilDiv((long) end - first, step));

    if (receiver instanceof String string) {
      if (step == 1) return string.substring(first, first + count);
      // Bazel slices Java UTF-16 code units, like indexing.
      var chars = new char[count];
      for (int i = 0; i < count; i++) chars[i] = string.charAt(first + i * step);
      return new String(chars);
    }
    var list = Values.iterable(receiver, at);
    var items = new ArrayList<Object>(count);
    for (int i = 0; i < count; i++) items.add(list.get(first + i * step));
    return receiver instanceof Tuple ? Values.tuple(items, at) : Values.list(items);
  }

  private static int clip(int index, int size, int least, int greatest) {
    return Math.clamp(index < 0 ? index + size : index, least, greatest);
  }

  private static int integer(Object value, String bound, Node at) {
    if (value instanceof BigInteger number) {
      if (number.bitLength() <= 31) return number.intValue();
      throw new StarException(
          "got " + number + " for " + bound + ", want value in signed 32-bit range", at);
    }
    throw new StarException("got " + Values.type(value) + " for " + bound + ", want int", at);
  }
}
