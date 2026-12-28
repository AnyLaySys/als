import sui.k.als.ManagerService.Status;

class ServiceMatrix {
    public static void main(String[] args) {
        if (!Status.Stopped.autoStart(false) || Status.Stopped.autoStart(true))
            throw new AssertionError("Explicit pause must survive Activity recreation");
        for (var state : Status.values()) {
            if (state != Status.Stopped && state.autoStart(false)) throw new AssertionError(state);
            if (state != Status.Ready && state.requestStop() != state) throw new AssertionError(state);
        }
        var stopping = Status.Ready.requestStop();
        if (stopping != Status.Stopping || stopping.afterLoss() != stopping ||
            Status.Ready.afterLoss() != Status.Disconnected) throw new AssertionError();
        System.out.println("Service transitions passed");
    }
}
