package org.solarframework.backup;

import org.solarframework.backup.dto.BackupEntry;
import org.solarframework.backup.spring.BackupService;

import static org.solarframework.backup.spring.BackupRegistry.SolarBackup;

/**
 * Backups with no application context anywhere - building the service is the whole of the setup, which is what a
 * plugin carrying this module does too. With no database manager built, a backup holds the included paths only.
 */
public class Backup_PlainMain {

    static void main(String[] args) {
        new BackupService();
        BackupEntry taken = SolarBackup.take("plain demo");
        System.out.println(taken.id() + ": " + taken.paths() + ", " + taken.sizeBytes() + " bytes, skipped " + taken.skipped());
        SolarBackup.list().forEach(b -> System.out.println(b.takenAt() + "  " + b.id() + "  " + b.note()));
    }
}
