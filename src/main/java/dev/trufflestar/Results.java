package dev.trufflestar;

import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.interop.InvalidArrayIndexException;
import com.oracle.truffle.api.interop.TruffleObject;
import com.oracle.truffle.api.interop.UnknownIdentifierException;
import com.oracle.truffle.api.library.ExportLibrary;
import com.oracle.truffle.api.library.ExportMessage;
import java.util.List;

/** Immutable arrays of targets, source names, or member names for polyglot callers. */
@ExportLibrary(InteropLibrary.class)
final class Results implements TruffleObject {
  private final List<?> values;

  private Results(List<?> values) {
    this.values = List.copyOf(values);
  }

  static Object targets(List<Filegroup> targets) {
    return new Results(targets);
  }

  @ExportMessage
  boolean hasArrayElements() {
    return true;
  }

  @ExportMessage
  long getArraySize() {
    return values.size();
  }

  @ExportMessage
  boolean isArrayElementReadable(long index) {
    return index >= 0 && index < values.size();
  }

  @ExportMessage
  Object readArrayElement(long index) throws InvalidArrayIndexException {
    if (!isArrayElementReadable(index)) throw InvalidArrayIndexException.create(index);
    return values.get((int) index);
  }

  @ExportLibrary(InteropLibrary.class)
  static final class Filegroup implements TruffleObject {
    private static final Results KEYS = new Results(List.of("name", "srcs"));
    private final String name;
    private final Results srcs;

    Filegroup(String name, List<String> srcs) {
      this.name = name;
      this.srcs = new Results(srcs);
    }

    @ExportMessage
    boolean hasMembers() {
      return true;
    }

    @ExportMessage
    Object getMembers(boolean includeInternal) {
      return KEYS;
    }

    @ExportMessage
    boolean isMemberReadable(String member) {
      return member.equals("name") || member.equals("srcs");
    }

    @ExportMessage
    Object readMember(String member) throws UnknownIdentifierException {
      return switch (member) {
        case "name" -> name;
        case "srcs" -> srcs;
        default -> throw UnknownIdentifierException.create(member);
      };
    }
  }
}
