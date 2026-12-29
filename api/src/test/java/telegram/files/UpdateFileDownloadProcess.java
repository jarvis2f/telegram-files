package telegram.files;


import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import telegram.files.repository.FileRecord;

public class UpdateFileDownloadProcess {

    public static void main(String[] args) {
        if (args.length < 6) {
            System.out.println("Usage: UpdateFileDownloadProcess <telegramId> <fileId> <uniqueId> <localPath> <downloadStatus> <completionDate>");
            System.exit(1);
        }
        System.out.println("Process: " + ProcessHandle.current().pid() + " started");

        long telegramId = Long.parseLong(args[0]);
        int fileId = Integer.parseInt(args[1]);
        String uniqueId = args[2];
        String localPath = args[3];
        String downloadStatus = args[4];
        Long completionDate = Long.parseLong(args[5]);

        try {
            Vertx vertx = Vertx.vertx();
            Future<String> deployVerticle = vertx.deployVerticle(new DataVerticle());
            MessyUtils.await(deployVerticle);

            Future<JsonObject> future = DataVerticle.fileRepository.updateDownloadStatus(telegramId,
                    fileId,
                    uniqueId,
                    localPath,
                    FileRecord.DownloadStatus.valueOf(downloadStatus),
                    completionDate);
            MessyUtils.await(future);
            System.out.println("Process: " + ProcessHandle.current().pid() + " finished");
            System.exit(0);
        } catch (Exception e) {
            System.out.println("Process: " + ProcessHandle.current().pid() + " failed");
            e.printStackTrace();
            System.exit(1);
        }
    }

}
