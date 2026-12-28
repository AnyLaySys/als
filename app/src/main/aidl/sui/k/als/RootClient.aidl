package sui.k.als;

interface RootClient {
    void ready(IBinder endpoint);
    String execute(String request);
}
