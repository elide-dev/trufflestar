package dev.trufflestar;

import com.oracle.truffle.api.CallTarget;
import com.oracle.truffle.api.Option;
import com.oracle.truffle.api.TruffleLanguage;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.instrumentation.ProvidedTags;
import com.oracle.truffle.api.instrumentation.StandardTags;
import com.oracle.truffle.api.source.Source;
import java.util.Map;
import org.graalvm.options.OptionCategory;
import org.graalvm.options.OptionDescriptors;
import org.graalvm.options.OptionKey;
import org.graalvm.options.OptionStability;
import org.graalvm.options.OptionValues;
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

  @Option(
      name = "TypeSyntax",
      help = "Accept experimental Bazel type syntax in .bzl files without type checking.",
      category = OptionCategory.USER,
      stability = OptionStability.STABLE,
      sandbox = SandboxPolicy.CONSTRAINED)
  static final OptionKey<Boolean> TYPE_SYNTAX = new OptionKey<>(false);

  @Override
  protected OptionDescriptors getOptionDescriptors() {
    return new StarLanguageOptionDescriptors();
  }

  @Override
  protected boolean areOptionsCompatible(OptionValues first, OptionValues next) {
    // Language instances key the engine's parse cache. Never reuse a typed
    // module in a context where the same source must be a syntax error.
    return first.get(TYPE_SYNTAX).equals(next.get(TYPE_SYNTAX));
  }

  @Override
  protected Execution createContext(Env env) {
    return new Execution(env);
  }

  @Override
  protected CallTarget parse(ParsingRequest request) {
    Source source = request.getSource();
    boolean typed = source.getName().endsWith(".bzl") && MODULES.get(null).typeSyntax();
    return Lowering.compile(this, source, Frontend.parse(source, typed), typed);
  }
}
