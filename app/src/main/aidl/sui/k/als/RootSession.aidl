package sui.k.als;
import sui.k.als.RootClient;

interface RootSession {
    void attach(RootClient client);
    String inventory();
    void launch(int slot, String ticket, String launch);
    void reconnect(int slot, String ticket, String run);
    void stopWorker(int slot, String run);
    String switchStats(int slot);
    oneway void detach(RootClient client);
    void stopManager();
}
