package dev.trufflestar.bazel;

import static com.google.common.base.Preconditions.checkNotNull;

import com.google.devtools.build.lib.server.FailureDetails.FailureDetail;
import com.google.devtools.build.lib.util.DetailedExitCode;
import com.google.protobuf.MessageOrBuilder;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;

@TargetClass(DetailedExitCode.class)
final class Target_com_google_devtools_build_lib_util_DetailedExitCode {
  @Substitute
  static MessageOrBuilder getCategorySubmessage(FailureDetail detail) {
    // BlazeCommandDispatcher creates a command failure as its initial result on every invocation.
    // Avoid initializing the reflective accessors for the entire FailureDetail oneof on this path.
    if (detail.hasCommand()) return detail.getCommand();

    // failure_details.proto reserves 101 through 10000 for category submessages.
    int number = detail.getCategoryCase().getNumber();
    MessageOrBuilder category = null;
    if (number > 100 && number <= 10_000) {
      var field = FailureDetail.getDescriptor().findFieldByNumber(number);
      category = (MessageOrBuilder) detail.getField(field);
    }
    return checkNotNull(category, "FailureDetail missing category submessage: %s", detail);
  }
}
