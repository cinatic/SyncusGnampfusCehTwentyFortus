package de.c24.hibiscus;

import de.willuhn.jameica.hbci.synchronize.jobs.SynchronizeJob;
import de.willuhn.util.ProgressMonitor;

public interface C24SynchronizeJob extends SynchronizeJob
{
	void execute(ProgressMonitor monitor) throws Exception;
}
