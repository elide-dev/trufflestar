package dev.trufflestar.bazel;

import com.google.devtools.build.lib.actions.LocalHostCapacity;
import com.google.devtools.build.lib.actions.ResourceSet;
import com.google.devtools.build.lib.buildtool.BuildRequestOptions;
import com.google.devtools.build.lib.util.ResourceConverter;
import com.google.devtools.common.options.OptionsParser;
import com.google.devtools.common.options.OptionsParsingException;

/** Check the real option default and the uncapped Bazel resource expressions. */
public final class FilesystemThreadsTest {
  private static void check(int expected, String... options) throws OptionsParsingException {
    var parser = OptionsParser.builder().optionsClasses(BuildRequestOptions.class).build();
    parser.parse(options);
    int actual = parser.getOptions(BuildRequestOptions.class).fsvcThreads;
    if (actual != expected) {
      throw new AssertionError("Expected " + expected + " filesystem workers, got " + actual);
    }
  }

  public static void main(String[] args) throws OptionsParsingException {
    int cpus = ResourceConverter.HOST_CPUS_SUPPLIER.get();
    int workers = Math.max(1, Math.min(8, cpus));
    String flag = "--experimental_fsvc_threads=";
    check(workers);
    check(workers, flag + "auto");
    check(workers * 2, flag + "auto*2");
    check(cpus, flag + "HOST_CPUS");
    check(1, flag + "1");
    check(200, flag + "200");
    try {
      check(0, flag + "0");
      throw new AssertionError("Accepted zero filesystem workers");
    } catch (OptionsParsingException expected) {
      // Keep the upstream lower bound for explicit overrides.
    }
    // Use the converter directly since OptionsParser can cache its default values.
    var converter = new BuildRequestOptions.ThreadConverter();
    for (int host : new int[] {1, 2, 8, 64}) {
      LocalHostCapacity.setLocalHostCapacity(ResourceSet.createWithRamCpu(1024, host));
      if (converter.convert("auto") != Math.min(host, 8) || converter.convert("HOST_CPUS") != host) {
        throw new AssertionError("Incorrect worker policy for " + host + " CPUs");
      }
    }
  }
}
