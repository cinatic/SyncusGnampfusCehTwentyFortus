package de.c24.hibiscus;

import java.rmi.RemoteException;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;

import javax.annotation.Resource;

import de.willuhn.jameica.hbci.SynchronizeOptions;
import de.willuhn.jameica.hbci.rmi.Konto;
import de.willuhn.jameica.hbci.synchronize.jobs.SynchronizeJob;
import de.willuhn.logging.Logger;

public class C24SynchronizeJobProviderKontoauszug implements C24SynchronizeJobProvider
{
	/** Offizielle Bankleitzahl der C24 Bank GmbH. */
	public static final String C24_BLZ = "10010123";

	@Resource
	private C24SynchronizeBackend backend = null;

	private final List<Class<? extends SynchronizeJob>> jobs;

	public C24SynchronizeJobProviderKontoauszug()
	{
		jobs = new ArrayList<Class<? extends SynchronizeJob>>();
		jobs.add(C24SynchronizeJobKontoauszug.class);
	}

	@Override
	public List<SynchronizeJob> getSynchronizeJobs(Konto k)
	{
		Class<C24SynchronizeJobKontoauszug> type = C24SynchronizeJobKontoauszug.class;
		List<SynchronizeJob> result = new LinkedList<SynchronizeJob>();

		for (Konto kt : backend.getSynchronizeKonten(k))
		{
			try
			{
				if (!backend.supports(type, kt))
				{
					continue;
				}

				SynchronizeOptions options = new SynchronizeOptions(kt);
				if (!options.getSyncKontoauszuege() && !options.getSyncSaldo())
				{
					continue;
				}

				C24SynchronizeJobKontoauszug job = (C24SynchronizeJobKontoauszug) backend.create(type, kt);
				job.setContext(SynchronizeJob.CTX_ENTITY, kt);
				result.add(job);
			}
			catch (Exception e)
			{
				Logger.error("unable to load C24 synchronize jobs", e);
			}
		}

		return result;
	}

	@Override
	public List<Class<? extends SynchronizeJob>> getJobTypes()
	{
		return jobs;
	}

	@Override
	public boolean supports(Class type, Konto konto)
	{
		try
		{
			return konto != null && C24_BLZ.equals(konto.getBLZ());
		}
		catch (RemoteException e)
		{
			return false;
		}
	}

	@Override
	public int compareTo(Object o)
	{
		return 1;
	}
}
