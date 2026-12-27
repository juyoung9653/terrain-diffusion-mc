import com.github.xandergos.terraindiffusionmc.world.geology.RockColumn;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import static com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel.*;

/** Evaluate the production beds at the supplied scale-one above-sea block coordinates. */
public class BedProbe {
    public static void main(String[] args) throws Exception {
        long seed = Long.parseLong(args[0]);
        var input = new BufferedReader(new InputStreamReader(System.in));
        for (String line; (line = input.readLine()) != null;) {
            String[] pos = line.split(" ");
            var rock = new RockColumn(seed, Integer.parseInt(pos[0]), Integer.parseInt(pos[2]), 1, 30, -64);
            System.out.println(switch (rock.host(Integer.parseInt(pos[1]))) {
                case ROCK_STONE -> "minecraft:stone";
                case ANDESITE -> "minecraft:andesite";
                case ROCK_GRANITE -> "minecraft:granite";
                case ROCK_TUFF -> "minecraft:tuff";
                default -> throw new IllegalArgumentException("Unexpected upper host at " + line);
            });
        }
    }
}
