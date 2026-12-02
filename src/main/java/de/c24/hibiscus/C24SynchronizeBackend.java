package de.c24.hibiscus;

import java.rmi.RemoteException;
import java.util.ArrayList;
import java.util.List;

import javax.annotation.Resource;

import de.willuhn.annotation.Lifecycle;
import de.willuhn.annotation.Lifecycle.Type;
import de.willuhn.jameica.hbci.rmi.Konto;
import de.willuhn.jameica.hbci.synchronize.AbstractSynchronizeBackend;
import de.willuhn.jameica.hbci.synchronize.SynchronizeBackend;
import de.willuhn.jameica.hbci.synchronize.SynchronizeEngine;
import de.willuhn.jameica.hbci.synchronize.SynchronizeJobProvider;
import de.willuhn.util.ProgressMonitor;

@Lifecycle(Type.CONTEXT)
public class C24SynchronizeBackend extends AbstractSynchronizeBackend<C24SynchronizeJobProvider>
{
	@Resource
	private SynchronizeEngine engine = null;

	@Override
	public String getName()
	{
		return "C24 Bank";
	}

	@Override
	protected JobGroup createJobGroup(Konto k)
	{
		return new C24JobGroup(k);
	}

	@Override
	protected Class<C24SynchronizeJobProvider> getJobProviderInterface()
	{
		return C24SynchronizeJobProvider.class;
	}

	@Override
	public List<String> getPropertyNames(Konto konto)
	{
		try
		{
			if (konto == null || !this.getClass().getName().equals(konto.getBackendClass()))
			{
				return null;
			}
			return new ArrayList<String>();
		}
		catch (RemoteException e)
		{
			return null;
		}
	}

	@Override
	public List<Konto> getSynchronizeKonten(Konto k)
	{
		List<Konto> list = super.getSynchronizeKonten(k);
		List<Konto> result = new ArrayList<Konto>();

		for (Konto konto : list)
		{
			if (konto != null)
			{
				SynchronizeBackend backend = engine.getBackend(konto);
				if (backend != null && backend.equals(this))
				{
					result.add(konto);
				}
			}
		}
		return result;
	}

	protected class C24JobGroup extends JobGroup
	{
		protected C24JobGroup(Konto k)
		{
			super(k);
		}

		@Override
		protected void sync() throws Exception
		{
			ProgressMonitor monitor = worker.getMonitor();
			this.checkInterrupted();

			for (Object job : this.jobs)
			{
				this.checkInterrupted();
				C24SynchronizeJob c24Job = (C24SynchronizeJob) job;
				c24Job.execute(monitor);
			}
		}
	}
}
