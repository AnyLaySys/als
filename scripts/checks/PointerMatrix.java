import sui.k.als.qemu.vm.PointerGesture;

// Exercises the exact state machine used by both Android views without an Android runtime.
public final class PointerMatrix extends PointerGesture {
    private final StringBuilder events = new StringBuilder();
    private boolean held;
    private int cases;

    private PointerMatrix() { super(8, 32, 300); }
    @Override protected void position(float x, float y) { events.append(" at").append((int)x).append(',').append((int)y); }
    @Override protected void offset(float dx, float dy) { events.append(" by").append((int)dx).append(',').append((int)dy); }
    @Override protected void left(boolean down) {
        if (held == down) throw new AssertionError("Unbalanced left button");
        held = down;
        events.append(down ? " down" : " up");
    }
    @Override protected void click(int button) { events.append(" click").append(button); }
    @Override protected void wheel(int direction) { events.append(" wheel").append(direction); }

    private void check(String expected) {
        if (held || !events.toString().trim().equals(expected))
            throw new AssertionError("Expected [" + expected + "] got [" + events + "] held=" + held);
        events.setLength(0);
        cases++;
        cancel();
    }

    private void run() {
        down(10, 20, false, 0);
        move(14, 19, 0);
        up(75);
        down(15, 19, false, 180);
        up(220);
        down(20, 19, false, 600);
        up(650);
        check("at10,20 click1 at10,20 click1 at20,19 click1");

        down(10, 20, false, 0);
        move(24, 20, 0);
        move(40, 60, 0);
        up(150);
        check("at10,20 down at24,20 at40,60 up");

        down(10, 20, true, 0);
        move(24, 20, 0);
        hold();
        move(40, 60, 0);
        up(600);
        check("by14,0 by16,40");

        down(10, 20, true, 0);
        up(60);
        finishTap();
        finishTap();
        check("click1");

        down(10, 20, true, 0);
        up(60);
        down(16, 24, true, 150);
        move(36, 18, 0);
        up(280);
        finishTap();
        check("down by20,-6 up");

        down(10, 20, true, 0);
        up(60);
        down(16, 24, true, 150);
        up(260);
        check("click1 click1");

        down(10, 20, true, 0);
        up(60);
        down(10, 20, true, 350);
        move(30, 30, 0);
        up(400);
        check("click1 by20,10");

        down(10, 20, true, 0);
        up(60);
        down(130, 20, true, 150);
        move(150, 30, 0);
        up(250);
        check("click1 by20,10");

        down(10, 20, true, 0);
        up(60);
        cancel();
        finishTap();
        check("");

        down(10, 20, true, 0);
        up(60);
        down(10, 20, true, 150);
        hold();
        cancel();
        finishTap();
        check("down up");

        for (boolean relative : new boolean[]{false, true}) {
            String start = relative ? "" : "at10,20 ";
            down(10, 20, relative, 0);
            hold();
            hold();
            move(12, 21, 0);
            move(26, 40, 0);
            up(900);
            check(start + "down " + (relative ? "by16,20" : "at26,40") + " up");

            down(10, 20, relative, 0);
            hold();
            cancel();
            cancel();
            up(700);
            check(start + "down up");

            down(10, 20, relative, 0);
            addFinger(2, 50, 20, 80);
            hold();
            lift(90, 20);
            move(91, 21, 0);
            up(160);
            check(start + "click2");

            down(10, 20, relative, 0);
            addFinger(2, 50, 20, 80);
            addFinger(3, 75, 20, 80);
            lift(50, 20);
            lift(10, 20);
            up(190);
            check(start + "click4");

            down(10, 20, relative, 0);
            addFinger(2, 50, 20, 80);
            move(50, 35, 80);
            move(50, 53, 80);
            move(50, 85, 80);
            move(50, 51, 80);
            lift(10, 51);
            move(10, 135, 0);
            up(850);
            check(start + "wheel-1 wheel-1 wheel1");

            down(10, 20, relative, 0);
            addFinger(2, 50, 20, 80);
            move(50, 20, 110);
            lift(105, 20);
            up(170);
            check(start.trim());

            down(10, 20, relative, 0);
            hold();
            addFinger(2, 50, 20, 80);
            lift(90, 20);
            up(800);
            check(start + "down up");

            down(10, 20, relative, 0);
            addFinger(2, 50, 20, 80);
            lift(90, 20);
            move(121, 20, 0);
            up(170);
            check(start.trim());
        }
        System.out.println(cases + " pointer gesture cases passed");
    }
    public static void main(String[] args) { new PointerMatrix().run(); }
}
