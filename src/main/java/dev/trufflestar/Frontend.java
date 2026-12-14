package dev.trufflestar;

import com.oracle.graal.python.pegparser.AbstractParser;
import com.oracle.graal.python.pegparser.InputType;
import com.oracle.graal.python.pegparser.ParserCallbacks;
import com.oracle.graal.python.pegparser.StarParser;
import com.oracle.graal.python.pegparser.sst.ModTy;
import com.oracle.graal.python.pegparser.tokenizer.SourceRange;
import com.oracle.graal.python.pegparser.tokenizer.Token;
import com.oracle.graal.python.pegparser.tokenizer.Tokenizer;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.source.Source;
import com.oracle.truffle.api.source.SourceSection;
import java.util.EnumSet;

/** Keep Python's lexical conveniences from silently changing Starlark input. */
final class Frontend implements ParserCallbacks {
  private final Source source;

  private Frontend(Source source) {
    this.source = source;
  }

  static ModTy.Module parse(Source source) {
    String text = source.getCharacters().toString();
    Frontend frontend = new Frontend(source);
    frontend.checkTokens(text);
    StarParser parser =
        new StarParser(
            text, frontend, InputType.FILE, EnumSet.noneOf(AbstractParser.Flags.class), 10);
    return (ModTy.Module) parser.parse();
  }

  // The PEG parser normalizes names, decodes escapes and folds adjacent literals into one constant.
  private void checkTokens(String text) {
    Tokenizer lexer = Tokenizer.fromString(this, text, EnumSet.of(Tokenizer.Flag.EXEC_INPUT), null);
    boolean previousString = false;
    while (true) {
      Token token = lexer.next();
      SourceRange range = token.sourceRange;
      switch (token.type) {
        case Token.Kind.ENDMARKER, Token.Kind.ERRORTOKEN -> {
          return; // Let the parser report malformed input with its full diagnostic.
        }
        case Token.Kind.NAME -> {
          if (lexer.getTokenCodePoints(token).toJavaString().chars().anyMatch(c -> c > 127)) {
            throw new StarException("only ASCII identifiers are supported", section(source, range));
          }
        }
        case Token.Kind.FSTRING_START ->
            throw new StarException("string prefixes are unsupported", section(source, range));
        case Token.Kind.STRING -> {
          if (previousString) {
            throw new StarException("use + between adjacent strings", section(source, range));
          }
          String raw = lexer.getTokenCodePoints(token).toJavaString();
          if (raw.charAt(0) != '\'' && raw.charAt(0) != '"') {
            throw new StarException("string prefixes are unsupported", section(source, range));
          }
          // The parser removes escaped physical newlines, preserving indentation.
          for (int i = 0; i < raw.length(); i++) {
            if (raw.charAt(i) == '\\' && "\\'\"abfnrtv\n".indexOf(raw.charAt(++i)) < 0) {
              throw new StarException("unsupported string escape", section(source, range));
            }
          }
        }
      }
      previousString = token.type == Token.Kind.STRING;
    }
  }

  // GraalPy counts code points. Truffle indexes UTF-16 code units, including both halves of CRLF.
  static SourceSection section(Source source, SourceRange range) {
    int start = offset(source, range.startLine, range.startColumn);
    int end = offset(source, range.endLine, range.endColumn);
    return source.createSection(start, Math.max(0, end - start));
  }

  private static int offset(Source source, int line, int column) {
    if (line < 1) return 0;
    if (line > source.getLineCount()) return source.getLength();
    int index = source.getLineStartOffset(line);
    int end = index + source.getLineLength(line);
    CharSequence text = source.getCharacters();
    if (index == 0 && end > 0 && text.charAt(0) == '\uFEFF') index++;
    for (int i = 0; i < column && index < end; i++) {
      index += Character.charCount(Character.codePointAt(text, index));
    }
    return index;
  }

  @Override
  public RuntimeException onError(ErrorType type, SourceRange range, String message) {
    throw new StarException(message, section(source, range));
  }

  @Override
  public RuntimeException reportIncompleteSource(int line) {
    throw new StarException("incomplete input", section(source, new SourceRange(line, 0, line, 0)));
  }

  @Override
  public void onWarning(WarningType type, SourceRange range, String message) {
    throw new StarException(message, section(source, range));
  }

  @Override
  public void safePointPoll() {
    TruffleSafepoint.poll(null);
  }
}
