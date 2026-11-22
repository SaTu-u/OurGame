package dev.ourgame.mila;

import org.bukkit.World;
import org.bukkit.block.Block;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * A* for a player-sized walker that may also dig, modelled on Baritone's pathfinder
 * (https://github.com/cabaletta/baritone, LGPL-3.0): costs are in ticks, a block in the way costs its break time,
 * moves are traverse, ascend (one up), descend/fall (up to three down) and dig straight down. Without a break cost
 * function it only walks. When the goal is not reached within the node limit, the path to the node closest to the
 * goal is returned, and the caller walks it and plans again (Baritone's segmented pathing).
 */
final class DigPathFinder {

    /** Ticks to break a block, or a negative number when she must not break it. */
    interface BreakCost {
        double ticks(Block b);
    }

    interface Goal {
        boolean reached(int x, int y, int z);

        /** Estimated distance to the goal in blocks. */
        double h(int x, int y, int z);
    }

    record Result(List<int[]> path, boolean reachedGoal, double bestH) {
    }

    // Baritone ActionCosts, in ticks
    static final double WALK = 20 / 4.317;
    static final double JUMP = 2.2;
    static final double BREAK_EXTRA = 2.0;
    static final double WATER = 20 / 2.2 - WALK;
    private static final double INF = 1e9;
    /** About what one block of digging costs compared with one block of walking. */
    static final double DIG_WEIGHT = 4.0;

    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    private static final int[] DY_ORDER = {0, 1, -1, -2, -3};

    private record Node(int x, int y, int z, double g, double f, Node parent) {
    }

    private DigPathFinder() {
    }

    static Result find(World w, int sx, int sy, int sz, Goal goal, BreakCost cost, int maxNodes) {
        return new Search(w, sx, sy, sz, goal, cost, maxNodes).run(Long.MAX_VALUE);
    }

    /**
     * One path search that can be spread over several ticks: run() works until a deadline and returns null when it
     * is not done yet, so a long dig search never freezes the server. Block facts are cached for the search.
     */
    static final class Search {
        private static final byte LOADED = 1, PASSABLE = 2, STANDABLE = 4, WATER = 8;

        private final World w;
        private final Goal goal;
        private final BreakCost cost;
        private final int maxNodes;
        /** Heuristic weight: 1 = plain A*; digging uses more, so the search heads for the goal through rock instead of
         *  exploring every cheap cave around (weighted A*, like Baritone's heuristic coefficients). */
        private final double weight;
        private final PriorityQueue<Node> open = new PriorityQueue<>((a, b) -> Double.compare(a.f(), b.f()));
        private final Map<Long, Double> best = new HashMap<>();
        private final Map<Long, Double> breakCache = new HashMap<>();
        private final Map<Long, Byte> info = new HashMap<>();
        private final Node s;
        private Node bestNode;
        private double bestH;
        private int explored;

        Search(World w, int sx, int sy, int sz, Goal goal, BreakCost cost, int maxNodes) {
            this(w, sx, sy, sz, goal, cost, maxNodes, cost == null ? 1.0 : DIG_WEIGHT);
        }

        Search(World w, int sx, int sy, int sz, Goal goal, BreakCost cost, int maxNodes, double weight) {
            this.w = w;
            this.weight = weight;
            this.goal = goal;
            this.cost = cost;
            this.maxNodes = maxNodes;
            int[] start = PathFinder.nearestWalkable(w, sx, sy, sz);
            if (start == null) start = new int[]{sx, sy, sz};
            s = new Node(start[0], start[1], start[2], 0, goal.h(start[0], start[1], start[2]) * WALK * weight, null);
            open.add(s);
            best.put(key(s.x(), s.y(), s.z()), 0.0);
            bestNode = s;
            bestH = goal.h(s.x(), s.y(), s.z());
        }

        String describe() {
            return "start " + s.x() + " " + s.y() + " " + s.z() + ", explored " + explored + ", open " + open.size()
                    + ", start h " + String.format(java.util.Locale.ROOT, "%.1f", goal.h(s.x(), s.y(), s.z()))
                    + ", best h " + String.format(java.util.Locale.ROOT, "%.1f", bestH);
        }

        /** Searches until done (returns the result) or until the deadline in System.nanoTime() (returns null). */
        Result run(long deadline) {
            int n0 = 0;
            while (!open.isEmpty() && explored < maxNodes) {
                if ((++n0 & 15) == 0 && System.nanoTime() > deadline) return null;
                Node n = open.poll();
                Double known = best.get(key(n.x(), n.y(), n.z()));
                if (known != null && known < n.g() - 1e-9) continue;
                explored++;
                if (goal.reached(n.x(), n.y(), n.z())) return new Result(reconstruct(n), true, 0);
                double hn = goal.h(n.x(), n.y(), n.z());
                if (hn < bestH) {
                    bestH = hn;
                    bestNode = n;
                }
                expand(n);
            }
            if (bestNode != s) return new Result(reconstruct(bestNode), false, bestH);
            return new Result(List.of(), false, bestH);
        }

        private void expand(Node n) {
            for (int[] d : DIRS) {
                boolean diag = d[0] != 0 && d[1] != 0;
                int nx = n.x() + d[0];
                int nz = n.z() + d[1];
                if (diag && (!clear(n.x() + d[0], n.y(), n.z()) || !clear(n.x(), n.y(), n.z() + d[1]))) continue;
                for (int dy : DY_ORDER) {
                    int ny = n.y() + dy;
                    double extra = 0;
                    if (dy == 1) {
                        if (diag) continue;
                        extra += clearCost(n.x(), n.y() + 2, n.z());   // head room for the jump
                    }
                    int top = dy < 0 ? n.y() + 1 : ny + 1;
                    for (int yy = ny; yy <= top && extra < INF; yy++) extra += clearCost(nx, yy, nz);
                    if (extra >= INF || (diag && extra > 0)) continue;
                    boolean water = (flags(nx, ny, nz) & WATER) != 0;
                    if ((flags(nx, ny - 1, nz) & STANDABLE) == 0 && !water) continue;
                    double step = WALK * (diag ? Math.sqrt(2) : 1)
                            + (dy > 0 ? JUMP : 0)
                            + (dy < 0 ? WALK * 0.2 + 2.0 * -dy : 0)
                            + (water ? DigPathFinder.WATER : 0)
                            + extra;
                    relax(n, nx, ny, nz, step);
                    if (cost == null || extra == 0) break;     // walking: the first height that works, like PathFinder
                }
            }
            if (cost != null) {                                // dig straight down (Baritone's MovementDownward)
                byte below = flags(n.x(), n.y() - 1, n.z());
                if ((below & LOADED) != 0 && (below & PASSABLE) == 0 && (flags(n.x(), n.y() - 2, n.z()) & STANDABLE) != 0) {
                    double t = breakTicks(n.x(), n.y() - 1, n.z());
                    if (t < INF) relax(n, n.x(), n.y() - 1, n.z(), WALK + t);
                }
            }
        }

        private void relax(Node n, int x, int y, int z, double step) {
            double g = n.g() + step;
            long k = key(x, y, z);
            Double prev = best.get(k);
            if (prev == null || g < prev - 1e-9) {
                best.put(k, g);
                open.add(new Node(x, y, z, g, g + goal.h(x, y, z) * WALK * weight, n));
            }
        }

        private byte flags(int x, int y, int z) {
            long k = key(x, y, z);
            Byte f = info.get(k);
            if (f == null) {
                Block b = PathFinder.block(w, x, y, z);
                byte v = 0;
                if (b != null) {
                    v |= LOADED;
                    if (PathFinder.passable(b)) v |= PASSABLE;
                    if (PathFinder.standable(b)) v |= STANDABLE;
                    if (PathFinder.isWater(b)) v |= WATER;
                }
                f = v;
                info.put(k, f);
            }
            return f;
        }

        private double clearCost(int x, int y, int z) {
            byte f = flags(x, y, z);
            if ((f & LOADED) == 0) return INF;
            if ((f & PASSABLE) != 0) return 0;
            if (cost == null) return INF;
            return breakTicks(x, y, z);
        }

        private double breakTicks(int x, int y, int z) {
            long k = key(x, y, z);
            Double c = breakCache.get(k);
            if (c == null) {
                double t = cost.ticks(w.getBlockAt(x, y, z));
                c = t < 0 ? INF : t + BREAK_EXTRA;
                breakCache.put(k, c);
            }
            return c;
        }

        private boolean clear(int x, int y, int z) {
            return (flags(x, y, z) & PASSABLE) != 0 && (flags(x, y + 1, z) & PASSABLE) != 0;
        }
    }

    private static List<int[]> reconstruct(Node n) {
        List<int[]> out = new ArrayList<>();
        for (Node c = n; c != null && c.parent() != null; c = c.parent()) out.add(new int[]{c.x(), c.y(), c.z()});
        Collections.reverse(out);
        return out;
    }

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | ((y + 2048) & 0xFFF);
    }

    // ------------------------------------------------------------------ common goals

    /** Stand where the block is right next to the feet or the head (6 directions), so it can be broken. */
    static Goal nextTo(Block target) {
        int tx = target.getX(), ty = target.getY(), tz = target.getZ();
        return new Goal() {
            @Override
            public boolean reached(int x, int y, int z) {
                int dfeet = Math.abs(tx - x) + Math.abs(ty - y) + Math.abs(tz - z);
                int dhead = Math.abs(tx - x) + Math.abs(ty - y - 1) + Math.abs(tz - z);
                return dfeet == 1 || dhead == 1;
            }

            @Override
            public double h(int x, int y, int z) {
                double dx = tx - x, dy = ty - (y + 0.5), dz = tz - z;
                return Math.max(0, Math.sqrt(dx * dx + dy * dy + dz * dz) - 1);
            }
        };
    }

    /** Stand where the eyes are within reach of the block's centre. */
    static Goal withinReach(Block target, double reach) {
        double tx = target.getX() + 0.5, ty = target.getY() + 0.5, tz = target.getZ() + 0.5;
        return new Goal() {
            @Override
            public boolean reached(int x, int y, int z) {
                if (x == target.getX() && z == target.getZ() && (y == target.getY() || y + 1 == target.getY())) return false;
                return dist(x, y, z) <= reach;
            }

            @Override
            public double h(int x, int y, int z) {
                return Math.max(0, dist(x, y, z) - reach);
            }

            private double dist(int x, int y, int z) {
                double dx = tx - (x + 0.5), dy = ty - (y + 1.62), dz = tz - (z + 0.5);
                return Math.sqrt(dx * dx + dy * dy + dz * dz);
            }
        };
    }

    /** Get within a distance of a point (a player, a mob, a chest). */
    static Goal near(double gx, double gy, double gz, double dist) {
        return new Goal() {
            @Override
            public boolean reached(int x, int y, int z) {
                return h0(x, y, z) <= dist;
            }

            @Override
            public double h(int x, int y, int z) {
                return Math.max(0, h0(x, y, z) - dist);
            }

            private double h0(int x, int y, int z) {
                double dx = gx - (x + 0.5), dy = gy - y, dz = gz - (z + 0.5);
                return Math.sqrt(dx * dx + dy * dy + dz * dz);
            }
        };
    }
}
