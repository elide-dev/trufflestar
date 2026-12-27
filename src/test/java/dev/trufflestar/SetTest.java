package dev.trufflestar;

import static org.junit.Assert.*;

import dev.trufflestar.StarlarkEngine.EvaluationException;
import dev.trufflestar.StarlarkEngine.Location;
import dev.trufflestar.StarlarkEngine.ModuleSource;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

public final class SetTest {
  private static final class Host implements StarlarkEngine.Host {
    @Override
    public boolean isPredeclared(String name) {
      return Set.of("check", "roundtrip", "supplied").contains(name);
    }

    @Override
    public ModuleSource load(String file, String label) {
      return new ModuleSource(label, "s = set([1])\nadd = s.add\n");
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object call(String name, List<Object> args, Map<String, Object> kwargs, Location loc) {
      if (name.equals("supplied")) return Set.of("frozen");
      if (name.equals("roundtrip")) {
        Set<?> set = (Set<?>) args.getFirst();
        assertSame(set, ((List<?>) args.get(1)).getFirst());
        if (set.size() == 1) ((Set<Object>) set).add("from host");
        else assertEquals(3, set.size());
        return set;
      }
      assertEquals("check", name);
      assertEquals(loc.toString(), List.of(true), args);
      return null;
    }
  }

  private static void run(String source) throws Exception {
    StarlarkEngine.execute("sets.star", source, new Host());
  }

  private static void fails(String source, String message) {
    var error = assertThrows(EvaluationException.class, () -> run(source));
    assertTrue(error.getMessage(), error.getMessage().contains(message));
  }

  @Test
  public void constructorOrderingMembershipAndKeySemantics() throws Exception {
    run(
        """
        check(type(set()) == "set" and not set() and str(set()) == "set()")
        s = set([3, 1, 3, 2])
        check(list(s) == [3, 1, 2] and len(s) == 3)
        check(repr([s]) == "[set([3, 1, 2])]")
        check(s == set([2, 1, 3]) and s != [3, 1, 2])
        check((s,) == (set([1, 2, 3]),) and s != {3: None, 1: None, 2: None})
        check(tuple(set({"z": 1, "a": 2})) == ("z", "a"))
        check([x for x in s if x != 1] == [3, 2])
        check(set(range(4)) == set((0, 1, 2, 3)))
        check(2.0 in s and True not in s and 4 not in s)
        recursive = []
        recursive.append(recursive)
        check(recursive not in s and (recursive,) not in s and set() not in s)
        n = set([1.0, 1, -0.0, 0, (1,), (1.0,), True])
        check(len(n) == 4 and type(list(n)[0]) == "float" and (1.0,) in n)
        check(n == set([True, (1.0,), 0, 1]))
        check(set([None]) and len(dir(n)) == 16 and hasattr(n, "isdisjoint"))
        """);
  }

  @Test
  public void algebraWithGeneralCollectionsAndDuplicateInputs() throws Exception {
    run(
        """
        a = set([3, 1, 2])
        b = set([1, 4, 5])
        check(list(a | b) == [3, 1, 2, 4, 5])
        check(list(a & b) == [1])
        check(list(a - b) == [3, 2])
        check(list(a ^ b) == [3, 2, 4, 5])
        check(a.issubset([3, 1, 2, 8]) and a.issuperset({1: 0, 3: 0}))
        check(a.isdisjoint(range(4, 6)) and not a.isdisjoint((2,)))
        check(list(a.union([5, 1], {8: 2})) == [3, 1, 2, 5, 8])
        check(list(a.intersection([2, 3, 1], (1, 3))) == [3, 1])
        check(list(a.difference((2, 2), set([1]))) == [3])
        check(list(a.symmetric_difference([2, 4, 2, 4])) == [3, 1, 4])
        copy = a.union()
        copy.clear()
        check(list(a) == [3, 1, 2] and not copy)
        """);
  }

  @Test
  public void updatesAndAugmentedAssignmentsPreserveAliases() throws Exception {
    run(
        """
        def modify(s):
            s |= set([2, 4, 7])
            s &= set([7, 4, 2])
            s -= set([7])
            s ^= set([4, 1])
        a = set([3, 2])
        box = [a]
        modify(a)
        check(list(a) == [2, 1])
        box[0] |= set([9])
        check(list(a) == [2, 1, 9] and a.pop() == 2)
        add = getattr(a, "add")
        check(add(1) == None and a.discard(2) == None)
        a.remove(1.0)
        a.update([1, 3], (5,), {4: None})
        a.intersection_update([5, 3, 1, 9], [9, 1, 5])
        a.difference_update([5], (7,))
        a.symmetric_difference_update([1, 3, 1, 3])
        check(list(a) == [9, 3])
        a.update(a)
        a.intersection_update(a)
        check(list(a) == [9, 3])
        a.symmetric_difference_update(a)
        check(not a)
        """);
  }

  @Test
  public void liveIterationAndFrozenModulesRejectMutations() throws Exception {
    fails("s = set([1])\nx = [s.clear() for i in s]", "temporarily immutable");
    fails(
        """
        def change(s):
            for x in s:
                for y in s:
                    pass
                s.add(2)
        change(set([1]))
        """,
        "temporarily immutable");
    fails("load(':s.bzl', 'add')\nadd(2)", "trying to mutate a frozen set");
    fails("load(':s.bzl', 's')\na = [s]\na[0] -= set()", "trying to mutate a frozen set");
    run("load(':s.bzl', 's')\nc = set(s)\nc.add(2)\ncheck(len(s) == 1 and len(c) == 2)");
  }

  @Test
  public void hostWritesAndGuestWritesPreserveAliases() throws Exception {
    run(
        """
        s = set([1])
        box = [s]
        t = roundtrip(s, box)
        t.add(2)
        check("from host" in t and 2 in s and 2 in box[0])
        check(roundtrip(s, box) == set([1, "from host", 2]))
        """);
    fails("supplied().clear()", "trying to mutate a frozen set");
  }

  @Test
  public void invalidArgumentsAndBounds() {
    fails("set([set()])", "unhashable type: 'set'");
    fails("{set(): 1}", "unhashable type: 'set'");
    fails("set([([], )])", "unhashable type: 'list'");
    fails("set().add([])", "unhashable type: 'list'");
    fails("set().pop()", "set is empty");
    fails("set().remove('x')", "not found in set");
    fails("set([1])[0]", "has no operator []");
    fails("set() < set()", "unsupported comparison");
    fails("set() | []", "unsupported binary operation");
    fails("set('abc')", "want 'iterable'");
    fails("set(elements=[])", "positional-only");
    fails("set().issuperset(1)", "want a collection of hashable elements");
    fails("set().issubset([], [])", "accepts no more than 1 positional argument");
    fails("set(range(1048577))", "size limit");
  }
}
