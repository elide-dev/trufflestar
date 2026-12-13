package dev.trufflestar;

import com.oracle.truffle.api.exception.AbstractTruffleException;
import com.oracle.truffle.api.interop.ExceptionType;
import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.library.ExportLibrary;
import com.oracle.truffle.api.library.ExportMessage;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.source.SourceSection;

@ExportLibrary(InteropLibrary.class)
final class StarException extends AbstractTruffleException {
  private final SourceSection section;
  private final ExceptionType type;

  StarException(String message, SourceSection section) {
    super(message);
    this.section = section;
    this.type = ExceptionType.PARSE_ERROR;
  }

  StarException(String message, Node location) {
    super(message, location);
    this.section = location.getEncapsulatingSourceSection();
    this.type = ExceptionType.RUNTIME_ERROR;
  }

  @ExportMessage
  ExceptionType getExceptionType() {
    return type;
  }

  @ExportMessage
  boolean hasSourceLocation() {
    return section != null;
  }

  @ExportMessage
  SourceSection getSourceLocation() {
    return section;
  }
}
