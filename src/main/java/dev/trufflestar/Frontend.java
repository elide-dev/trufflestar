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
    // Tooling doesn't know the invocation. Accept generic signatures without
    // reserving ordinary identifiers in files that may use the default dialect.
    return parse(source, false, source.getName().endsWith(".bzl") ? 12 : 10);
  }

  static ModTy.Module parse(Source source, boolean typeSyntax) {
    // Type aliases and generic signatures use the PEG grammar's 3.12 productions.
    return parse(source, typeSyntax, typeSyntax ? 12 : 10);
  }

  private static ModTy.Module parse(Source source, boolean typeSyntax, int version) {
    String text = source.getCharacters().toString();
    Frontend frontend = new Frontend(source);
    frontend.checkTokens(text, typeSyntax);
    StarParser parser =
        new StarParser(
            text, frontend, InputType.FILE, EnumSet.noneOf(AbstractParser.Flags.class), version);
    return (ModTy.Module) parser.parse();
  }

  // The PEG parser normalizes names, decodes escapes and folds adjacent literals into one constant.
  private void checkTokens(String text, boolean typeSyntax) {
    Tokenizer lexer = Tokenizer.fromString(this, text, EnumSet.of(Tokenizer.Flag.EXEC_INPUT), null);
    boolean previousString = false;
    boolean expectIdentifier = false;
    SourceRange typeCall = null;
    while (true) {
      Token token = lexer.next();
      SourceRange range = token.sourceRange;
      String name = null;
      switch (token.type) {
        case Token.Kind.ENDMARKER, Token.Kind.ERRORTOKEN -> {
          return; // Let the parser report malformed input with its full diagnostic.
        }
        case Token.Kind.NAME -> {
          // Bazel identifiers are ASCII. Check before the PEG parser can normalize e.g. K to K.
          name = lexer.getTokenCodePoints(token).toJavaString();
          for (int i = 0; i < name.length(); i++) {
            if (name.charAt(i) > 127) {
              var invalid = character(section(source, range), i);
              throw new StarException(
                  "invalid character: '" + invalid.getCharacters() + "'", invalid);
            }
          }
        }
        case Token.Kind.FSTRING_START ->
            throw new StarException("string prefixes are unsupported", section(source, range));
        case Token.Kind.STRING -> {
          if (previousString) {
            throw new StarException(
                "Implicit string concatenation is forbidden, use the + operator",
                section(source, range));
          }
          var literal = section(source, range);
          scanString(literal, literal.getCharacters().toString(), null);
        }
      }
      if (typeSyntax) {
        // Bazel reserves these two names only when type syntax is enabled.
        if (typeCall != null && token.type != Token.Kind.LPAR)
          throw new StarException("expected '(' after type keyword", section(source, typeCall));
        typeCall = null;
        if ("cast".equals(name) || "isinstance".equals(name)) {
          if (expectIdentifier)
            throw new StarException("expected an identifier", section(source, range));
          typeCall = range;
        }
        expectIdentifier = token.type == Token.Kind.DOT || "def".equals(name);
      }
      previousString = token.type == Token.Kind.STRING;
    }
  }

  // The PEG tokenizer normalizes CRLF before decoding. Bazel retains physical newlines
  // inside triple-quoted values, except where a backslash continues the line.
  static String stringValue(SourceSection token, String decoded) {
    if (token.getStartLine() == token.getEndLine()) return decoded;
    String spelling = token.getCharacters().toString();
    if (spelling.indexOf('\r') < 0) return decoded;
    var result = new StringBuilder(decoded.length());
    scanString(token, spelling, result);
    return result.toString();
  }

  private static final String ESCAPES = "\\'\"abfnrtv";
  private static final String DECODED = "\\'\"\007\b\f\n\r\t\013";

  // Validate before Python normalization. Only materialize the literal when the original
  // spelling contains carriage returns that the PEG parser would otherwise discard.
  private static void scanString(SourceSection token, String spelling, StringBuilder result) {
    boolean raw = spelling.startsWith("r");
    int prefix = raw ? 1 : 0;
    char quote = spelling.charAt(prefix);
    if (quote != '\'' && quote != '"') {
      throw new StarException("string prefixes are unsupported", token);
    }
    if (raw && result == null) return;
    int quotes =
        spelling.startsWith("\"\"\"", prefix) || spelling.startsWith("'''", prefix) ? 3 : 1;
    int end = spelling.length() - quotes;
    for (int i = prefix + quotes; i < end; i++) {
      char c = spelling.charAt(i);
      if (c != '\\') {
        if (result != null) result.append(c);
        continue;
      }
      if (++i >= end) throw new StarException("unclosed string literal", token);
      char escaped = spelling.charAt(i);
      if (escaped == '\r' || escaped == '\n') {
        if (escaped == '\r' && i + 1 < end && spelling.charAt(i + 1) == '\n') i++;
        if (raw) result.append("\\\n");
      } else if (raw) {
        result.append('\\').append(escaped);
      } else if (escaped >= '0' && escaped <= '7') {
        int value = escaped - '0';
        for (int digits = 1; digits < 3 && i + 1 < end; digits++) {
          char next = spelling.charAt(i + 1);
          if (next < '0' || next > '7') break;
          value = value * 8 + next - '0';
          i++;
        }
        if (value > 255) {
          throw new StarException(
              "octal escape sequence out of range (maximum is \\377)", character(token, i));
        }
        if (result != null) result.append((char) value);
      } else {
        int index = ESCAPES.indexOf(escaped);
        if (index < 0) {
          throw new StarException(
              "invalid escape sequence: \\" + escaped + ". Use '\\\\' to insert '\\'.",
              character(token, i));
        }
        if (result != null) result.append(DECODED.charAt(index));
      }
    }
  }

  private static SourceSection character(SourceSection token, int index) {
    int length = Character.charCount(Character.codePointAt(token.getCharacters(), index));
    return token.getSource().createSection(token.getCharIndex() + index, length);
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
