package dev.trufflestar;

import com.oracle.graal.python.pegparser.sst.ExprTy;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.source.SourceSection;

final class Subscripts {
  private Subscripts() {}

  static Expression lower(Lowering lowering, SourceSection source, ExprTy.Subscript subscript) {
    return new Index(
        source, lowering.expression(subscript.value), lowering.expression(subscript.slice));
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
}
