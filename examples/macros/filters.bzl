"""Helpers shared by documentation macros."""

def filter_docs(paths, skip = None):
    """Collect public Markdown documents.

    Args:
      paths: Package-relative document paths.
      skip: Optional filename suffix to exclude.

    Returns:
      Sorted paths with the excluded documents removed.
    """
    selected = []
    for path in sorted(paths):
        if skip and path.endswith(skip):
            continue

        # Exercise augmented assignment on the standalone evaluator's immutable lists.
        # buildifier: disable=list-append
        selected += [path]
    return selected
