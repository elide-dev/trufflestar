package dev.trufflestar.bazel;

import static dev.trufflestar.bazel.Target_com_google_devtools_build_lib_util_DetailedExitCode.getCategorySubmessage;

import com.google.devtools.build.lib.server.FailureDetails.Command;
import com.google.devtools.build.lib.server.FailureDetails.FailureDetail;
import com.google.devtools.build.lib.util.DetailedExitCode;
import com.google.protobuf.UnknownFieldSet;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Compare the substitution with the unmodified server JAR on the build JVM. */
public final class DetailedExitCodeTest {
  private static void check(Method original, FailureDetail detail)
      throws ReflectiveOperationException {
    Object expected;
    try {
      expected = original.invoke(null, detail);
    } catch (InvocationTargetException failure) {
      if (!(failure.getCause() instanceof NullPointerException missing)) throw failure;
      try {
        getCategorySubmessage(detail);
      } catch (NullPointerException actual) {
        if (missing.getMessage().equals(actual.getMessage())) return;
        throw new AssertionError("Different missing-category diagnostic", actual);
      }
      throw new AssertionError("Accepted a missing category", missing);
    }
    if (expected != getCategorySubmessage(detail)) {
      throw new AssertionError("Different category for " + detail.getCategoryCase());
    }
  }

  public static void main(String[] args) throws ReflectiveOperationException {
    var original =
        DetailedExitCode.class.getDeclaredMethod("getCategorySubmessage", FailureDetail.class);
    original.setAccessible(true);
    check(original, FailureDetail.getDefaultInstance());
    var builder =
        FailureDetail.newBuilder()
            .setMessage("Unknown command failure")
            .setCommand(Command.newBuilder().setCode(Command.Code.COMMAND_FAILURE_UNKNOWN));
    check(original, builder.build());
    builder.setCommand(Command.newBuilder().setCodeValue(100_000));
    check(original, builder.build());
    builder
        .clearCategory()
        .setUnknownFields(UnknownFieldSet.newBuilder().mergeVarintField(9999, 1).build());
    check(original, builder.build());
    for (var field : FailureDetail.getDescriptor().getFields()) {
      if (field.getContainingOneof() == null) continue;
      builder.setField(field, builder.newBuilderForField(field).build());
      check(original, builder.build());
    }
  }
}
