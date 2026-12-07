#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PIXELMON_JAR="${1:?Usage: $0 /path/to/pixelmon-8.4.2.jar}"
JAVAC="${JAVAC:-${JAVA_HOME:+$JAVA_HOME/bin/}javac}"
JAVA="${JAVA:-${JAVA_HOME:+$JAVA_HOME/bin/}java}"
mkdir -p "$ROOT/build"
T="$(mktemp -d "$ROOT/build/dog-collar.XXXXXX")"
trap 'rm -rf "$T"' EXIT
BREED_BUILD_DIR="$T/plugin" bash "$ROOT/build-local.sh" "$PIXELMON_JAR" '' "$T/plugin.jar" >/dev/null
TEST="$T/TestDogCollarResolver.java"
mkdir "$T/test-classes"
cat > "$TEST" <<'JAVA'
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import com.pixelmonmod.pixelmon.entities.pixelmon.stats.StatsType;

public final class TestDogCollarResolver {
    public static final class FakeType {
        public StatsType statAffected;
        FakeType(StatsType stat) { this.statAffected = stat; }
    }
    public static final class FakeEVAdjusting {
        public FakeType type;
        FakeEVAdjusting(StatsType stat) { this.type = new FakeType(stat); }
    }
    public static void main(String[] args) throws Exception {
        Class<?> service = Class.forName("cn.licry.breedconsume.service.BreedConsumeService");
        Method resolver = service.getDeclaredMethod("powerItemFromEvAdjusting", Object.class, String.class);
        resolver.setAccessible(true);
        StatsType[] stats = {StatsType.HP, StatsType.Attack, StatsType.Defence,
                StatsType.SpecialAttack, StatsType.SpecialDefence, StatsType.Speed, StatsType.None};
        int[] expected = {0, 1, 2, 3, 4, 5, -1};
        for (int i = 0; i < stats.length; i++) {
            Object result = resolver.invoke(null, new FakeEVAdjusting(stats[i]), "test");
            if (expected[i] < 0) {
                if (result != null) throw new AssertionError("Macho Brace/None must not resolve as a breeding Power Item");
                continue;
            }
            if (result == null) throw new AssertionError("No result for " + stats[i]);
            Field index = result.getClass().getDeclaredField("statIndex");
            index.setAccessible(true);
            if (index.getInt(result) != expected[i]) {
                throw new AssertionError(stats[i] + " mapped to wrong IV index");
            }
        }
        System.out.println("DOG_COLLAR_RESOLVER_OK");
    }
}
JAVA
"$JAVAC" -source 8 -target 8 -encoding UTF-8 \
  -cp "$T/plugin/classes:$T/plugin/stubs:$PIXELMON_JAR" \
  -d "$T/test-classes" "$TEST"
"$JAVA" -cp "$T/test-classes:$T/plugin/classes:$T/plugin/stubs:$PIXELMON_JAR" TestDogCollarResolver
