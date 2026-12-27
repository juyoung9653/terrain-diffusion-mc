package com.github.xandergos.terraindiffusionmc.pipeline;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class DirectionalTileFocusTest {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        var focus = new DirectionalTileFocus();
        UUID p = UUID.randomUUID();
        for (int x : new int[]{204,216,228}) check(focus.sample(p,x,-4,256)==null);
        check(focus.sample(p,240,-4,256).equals(new DirectionalTileFocus.Tile(256,-256)));
        check(focus.sample(p,230,-4,256)==null);
        check(focus.sample(p,230,-4,256)==null);
        check(focus.sample(p,-500,-4,256)==null);
        check(focus.sample(UUID.randomUUID(),-502,-4,256)==null);
        focus.reset();  // multiple players or a dimension change
        check(focus.sample(p,-508,-4,256)==null);
        focus.reset();
        check(focus.frontier(p,44,-4,256,160,1,0)==null);
        check(focus.frontier(p,54,-4,256,160,1,0)==null);
        check(focus.frontier(p,64,-4,256,160,-1,0)==null); // looking away
        check(focus.frontier(p,74,-4,256,160,1,0).equals(new DirectionalTileFocus.Tile(256,-256)));
        check(focus.frontier(p,64,-4,256,160,-1,0)==null); // reversal
        check(focus.frontier(p,-700,-4,256,160,-1,0)==null); // teleport
        check(focus.frontier(p,-710,-4,256,160,-1,0)==null);
        check(focus.frontier(p,-710,-4,256,160,1,0)==null);
        focus.reset();
        for (int x : new int[]{-44,-54}) check(focus.frontier(p,x,2,256,160,-1,0)==null);
        check(focus.frontier(p,-64,2,256,160,-1,0).equals(new DirectionalTileFocus.Tile(-512,0)));
        InferenceExecutor lane = new InferenceExecutor("test-idle");
        var scope = lane.openScope();
        CountDownLatch started=new CountDownLatch(1), done=new CountDownLatch(1);
        check(scope.submitIfIdle(()->{started.countDown(); done.await(); return null;}));
        check(started.await(5,TimeUnit.SECONDS));
        check(!scope.submitIfIdle(()->null));
        var foreground=scope.submit(InferenceExecutor.Priority.FOREGROUND,()->42);
        check(!scope.submitIfIdle(()->null));
        done.countDown(); check(foreground.get(5,TimeUnit.SECONDS)==42);
        lane.shutdownAndDrain();
        check(!scope.submitIfIdle(()->null));
        System.out.println("PASS signed tile focus, straight travel, reversal, stationary, teleport, changed player, atomic idle admission and scope close");
    }
}
