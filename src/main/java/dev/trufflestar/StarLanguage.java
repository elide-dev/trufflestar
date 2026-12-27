package dev.trufflestar;

import com.oracle.truffle.api.CallTarget;
import com.oracle.truffle.api.TruffleLanguage;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.instrumentation.ProvidedTags;
import com.oracle.truffle.api.instrumentation.StandardTags;
import com.oracle.truffle.api.source.Source;
import java.util.Map;
import org.graalvm.polyglot.SandboxPolicy;

@ProvidedTags(StandardTags.StatementTag.class)
@TruffleLanguage.Registration(
    id = "starlark",
    name = "TruffleStar",
    version = "0.2",
    characterMimeTypes = "application/x-starlark",
    sandbox = SandboxPolicy.CONSTRAINED,
    contextPolicy = TruffleLanguage.ContextPolicy.SHARED)
public final class StarLanguage extends TruffleLanguage<Execution> {
  record Module(Map<String, Integer> exports, MaterializedFrame globals) {}

  static final ContextReference<Execution> MODULES = ContextReference.create(StarLanguage.class);

  @Override
  protected Execution createContext(Env env) {
    return new Execution(env);
  }

  @Override
  protected CallTarget parse(ParsingRequest request) {
    Source source = request.getSource();
    return Lowering.compile(this, source, Frontend.parse(source));
  }
}
