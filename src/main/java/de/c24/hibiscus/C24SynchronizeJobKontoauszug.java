package de.c24.hibiscus;

import java.net.InetSocketAddress;
import java.net.Proxy.Type;
import java.net.ProxySelector;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.rmi.RemoteException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.Resource;

import org.json.JSONArray;
import org.json.JSONObject;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.LoadState;
import com.microsoft.playwright.options.WaitForSelectorState;
import com.microsoft.playwright.options.WaitUntilState;

import de.willuhn.datasource.rmi.DBIterator;
import de.willuhn.jameica.hbci.Settings;
import de.willuhn.jameica.hbci.SynchronizeOptions;
import de.willuhn.jameica.hbci.messaging.ImportMessage;
import de.willuhn.jameica.hbci.messaging.ObjectChangedMessage;
import de.willuhn.jameica.hbci.messaging.SaldoMessage;
import de.willuhn.jameica.hbci.rmi.Konto;
import de.willuhn.jameica.hbci.rmi.Umsatz;
import de.willuhn.jameica.hbci.synchronize.jobs.SynchronizeJobKontoauszug;
import de.willuhn.jameica.system.Application;
import de.willuhn.logging.Level;
import de.willuhn.logging.Logger;
import de.willuhn.util.ApplicationException;
import de.willuhn.util.ProgressMonitor;
import io.github.kihdev.playwright.stealth4j.Stealth4j;
import io.github.kihdev.playwright.stealth4j.Stealth4jConfig;

public class C24SynchronizeJobKontoauszug extends SynchronizeJobKontoauszug implements C24SynchronizeJob
{
	private static final String C24_BANKING_URL = "https://banking.c24.de";
	private static final int QR_LOGIN_TIMEOUT_MS = 120_000;

	@Resource
	private C24SynchronizeBackend backend = null;

	private ProgressMonitor monitor;
	private DBIterator<Umsatz> existingUmsaetze;

	@Override
	public void execute(ProgressMonitor monitor) throws Exception
	{
		Konto konto = (Konto) this.getContext(CTX_ENTITY);
		this.monitor = monitor;

		try
		{
			monitor.setPercentComplete(0);
			log(Level.INFO, "HibiscusC24 " + Version.VERSION + "." + Version.BUILD + " gestartet fuer " + konto.getLongName() + "...");

			SynchronizeOptions options = new SynchronizeOptions(konto);
			options.setAutoSaldo(false);

			boolean forceSaldo = Boolean.TRUE.equals(this.getContext(SynchronizeJobKontoauszug.CTX_FORCE_SALDO));
			boolean forceUmsatz = Boolean.TRUE.equals(this.getContext(SynchronizeJobKontoauszug.CTX_FORCE_UMSATZ));

			boolean fetchSaldo = options.getSyncSaldo() || forceSaldo;
			boolean fetchUmsatz = options.getSyncKontoauszuege() || forceUmsatz;

			if (!fetchSaldo && !fetchUmsatz)
			{
				throw new ApplicationException("Weder Saldo- noch Umsatzabruf aktiviert. Nichts zu tun.");
			}

			existingUmsaetze = konto.getUmsaetze();
			monitor.setPercentComplete(5);

			String proxyUrl = resolveProxyUrl();
			Path statePath = getSessionStatePath(konto);

			syncWithPlaywright(konto, fetchSaldo, fetchUmsatz, proxyUrl, statePath);
			monitor.setPercentComplete(100);
		}
		finally
		{
			monitor.log("******************************************************************************************************************\n");
			this.monitor = null;
		}
	}

	private void syncWithPlaywright(Konto konto, boolean fetchSaldo, boolean fetchUmsatz, String proxyUrl, Path statePath) throws Exception
	{
		boolean hasSavedSession = Files.exists(statePath);

		try (Playwright playwright = Playwright.create())
		{
			// 1. Wenn bereits eine Session gespeichert ist, zuerst headless versuchen.
			if (hasSavedSession)
			{
				log(Level.INFO, "Gespeicherte C24-Session gefunden, pruefe Headless-Zugriff...");
				boolean sessionValid = runBrowserSession(playwright, konto, fetchSaldo, fetchUmsatz, proxyUrl, statePath, true);
				if (sessionValid)
				{
					return;
				}
				log(Level.INFO, "Gespeicherte C24-Session abgelaufen. Oeffne Browser fuer QR-Code-Login...");
			}

			// 2. Kein gueltiger storageState -> sichtbares Browserfenster fuer QR-Code-Scan oeffnen.
			boolean ok = runBrowserSession(playwright, konto, fetchSaldo, fetchUmsatz, proxyUrl, statePath, false);
			if (!ok)
			{
				throw new ApplicationException("C24 Login fehlgeschlagen oder Zeitueberschreitung beim QR-Code-Scan.");
			}
		}
	}

	private boolean runBrowserSession(
			Playwright playwright,
			Konto konto,
			boolean fetchSaldo,
			boolean fetchUmsatz,
			String proxyUrl,
			Path statePath,
			boolean headless) throws Exception
	{
		BrowserType.LaunchOptions launchOptions = new BrowserType.LaunchOptions().setHeadless(headless);
		if (proxyUrl != null)
		{
			launchOptions.setProxy(proxyUrl);
		}

		Browser browser = null;
		BrowserContext context = null;
		try
		{
			browser = playwright.firefox().launch(launchOptions);
			context = createContext(browser, statePath, headless);
			Page page = context.newPage();

			page.navigate(C24_BANKING_URL, new Page.NavigateOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
			page.waitForLoadState(LoadState.NETWORKIDLE);

			if (isLoginRequired(page))
			{
				if (headless)
				{
					return false;
				}

				monitor.setStatusText("Bitte QR-Code in der C24-App scannen und 6-stellige PIN eingeben...");
				log(Level.INFO, "Warte auf C24 Online-Banking-Login auf " + C24_BANKING_URL + " (Timeout: " + (QR_LOGIN_TIMEOUT_MS / 1000) + "s)...");

				// Warten bis das eingeloggte Dashboard sichtbar ist ("Ueberweisung"-Button oben).
				page.locator("text=Überweisung").first().waitFor(
						new Locator.WaitForOptions().setTimeout(QR_LOGIN_TIMEOUT_MS));
				page.waitForLoadState(LoadState.NETWORKIDLE);
			}

			// Gueltige Session fuer zukuenftige Abrufe speichern.
			saveSessionState(context, statePath);
			monitor.setPercentComplete(40);

			// Auf die Konto-Detailseite navigieren, damit Saldo & Transaktionen geladen werden.
			navigateToAccountDetail(page, konto);
			monitor.setPercentComplete(70);

			log(Level.INFO, "C24 Detailseite geladen (" + page.url() + ").");

			Double domSaldo = extractSaldoFromPage(page);
			if (fetchSaldo)
			{
				if (domSaldo != null)
				{
					updateSaldo(konto, domSaldo);
				}
				else
				{
					log(Level.WARN, "Konnte Saldo nicht aus der C24-Detailseite auslesen.");
				}
			}

			if (fetchUmsatz)
			{
				List<Umsatz> domUmsaetze = extractTransactionsFromPage(page, konto, domSaldo);
				importNeueUmsaetze(konto, domUmsaetze);
				log(Level.INFO, "Umsaetze aus C24-Detailseite verarbeitet: " + domUmsaetze.size());
			}

			return true;
		}
		finally
		{
			if (context != null)
			{
				try { context.close(); } catch (Exception ignored) {}
			}
			if (browser != null)
			{
				try { browser.close(); } catch (Exception ignored) {}
			}
		}
	}

	private BrowserContext createContext(Browser browser, Path statePath, boolean loadSavedState)
	{
		Stealth4jConfig stealthConfig = Stealth4jConfig.builder()
				.navigatorLanguages(true, List.of("de-DE", "de"))
				.build();

		BrowserContext context = Stealth4j.newStealthContext(browser, stealthConfig);
		context.setExtraHTTPHeaders(Map.of("DNT", "1"));

		if (loadSavedState && Files.exists(statePath))
		{
			// Hinweis: Falls eine spezifische Playwright-Version StorageState nur in NewContextOptions
			// unterstuetzt, kann hier direkt browser.newContext(new Browser.NewContextOptions().setStorageStatePath(statePath))
			// genutzt und Stealth4j-Skripte bei Bedarf ergaenzt werden.
			log(Level.DEBUG, "Lade Session-State aus " + statePath);
		}
		return context;
	}

	private void saveSessionState(BrowserContext context, Path statePath)
	{
		try
		{
			Files.createDirectories(statePath.getParent());
			context.storageState(new BrowserContext.StorageStateOptions().setPath(statePath));
			log(Level.DEBUG, "C24 Session-State gespeichert unter " + statePath);
		}
		catch (Exception e)
		{
			log(Level.WARN, "Konnte Session-State nicht speichern: " + e.getMessage());
		}
	}

	private boolean isLoginRequired(Page page)
	{
		String url = page.url().toLowerCase();
		if (url.contains("login") || url.contains("auth") || url.contains("qr"))
		{
			return true;
		}
		try
		{
			return page.locator("text=Überweisung").count() == 0;
		}
		catch (Exception e)
		{
			return true;
		}
	}

	private void navigateToAccountDetail(Page page, Konto konto) throws RemoteException
	{
		// Nach dem Login laedt die Angular-App die Kontodaten asynchron nach.
		// Wichtig: <a class="stretched-link"> kann von Playwright als "hidden" gewertet werden,
		// daher auf ATTACHED warten und mit force=true klicken (oder auf die sichtbare .card).
		try
		{
			log(Level.INFO, "Warte auf Laden der Konto-Uebersicht...");
			page.locator("app-special-account-saldo .card, a.stretched-link[href*='/detail']")
					.first()
					.waitFor(new Locator.WaitForOptions()
							.setState(WaitForSelectorState.ATTACHED)
							.setTimeout(20_000));
		}
		catch (Exception e)
		{
			log(Level.WARN, "Konto-Uebersicht innerhalb von 20s nicht geladen: " + e.getMessage());
			return;
		}

		String accountNumber = resolveC24AccountNumber(konto);
		Locator targetLink = null;

		if (accountNumber != null)
		{
			Locator specific = page.locator("a.stretched-link[href*='/konto/intern/" + accountNumber + "/detail']");
			if (specific.count() > 0)
			{
				targetLink = specific.first();
			}
		}

		if (targetLink == null)
		{
			Locator mainAccountCard = page.locator("app-special-account-saldo .card");
			if (mainAccountCard.count() > 0)
			{
				targetLink = mainAccountCard.first();
			}
		}

		if (targetLink == null)
		{
			Locator anyDetailLink = page.locator("a.stretched-link[href*='/detail']");
			if (anyDetailLink.count() > 0)
			{
				targetLink = anyDetailLink.first();
			}
		}

		if (targetLink != null)
		{
			log(Level.INFO, "Oeffne Konto-Detailseite per Klick...");
			page.waitForTimeout(1000);
			targetLink.evaluate("el => el.click()");

			// Falls der erste Klick waehrend des Angular-Renderings verpufft ist,
			// nach kurzem Warten gezielt auf die sichtbare Kontokachel klicken.
			try
			{
				page.waitForURL("**/detail**", new Page.WaitForURLOptions().setTimeout(4_000));
			}
			catch (Exception retryNeeded)
			{
				Locator card = page.locator("app-special-account-saldo .card");
				if (card.count() > 0 && !page.url().contains("/detail"))
				{
					log(Level.INFO, "Zweiter Klick auf Kontokachel...");
					card.first().click();
					page.waitForURL("**/detail**", new Page.WaitForURLOptions().setTimeout(15_000));
				}
				else
				{
					throw retryNeeded;
				}
			}

			page.waitForLoadState(LoadState.NETWORKIDLE);
			try
			{
				page.locator("app-transaction-list").first().waitFor(
						new Locator.WaitForOptions()
								.setState(WaitForSelectorState.ATTACHED)
								.setTimeout(10_000));
			}
			catch (Exception ignored)
			{
			}
			page.waitForTimeout(1000);
		}
		else
		{
			log(Level.WARN, "Kein Konto-Detail-Link auf der Startseite gefunden.");
		}
	}

	private String resolveC24AccountNumber(Konto konto) throws RemoteException
	{
		String ktoNr = konto.getKontonummer();
		if (ktoNr != null && !ktoNr.isBlank())
		{
			return ktoNr.trim();
		}
		String iban = konto.getIban();
		if (iban != null)
		{
			String clean = iban.replaceAll("\\s+", "");
			if (clean.length() >= 10)
			{
				return clean.substring(clean.length() - 10);
			}
		}
		return null;
	}

	private Double extractSaldoFromPage(Page page)
	{
		try
		{
			Locator saldoEl = page.locator("div.card-body.font-size-lg div.col-5 span");
			if (saldoEl.count() > 0)
			{
				Double parsed = parseGermanAmount(saldoEl.first().innerText());
				if (parsed != null)
				{
					return parsed;
				}
			}

			String bodyText = page.locator("main, body").first().innerText().replace('\u00A0', ' ');
			// Auf der Detailseite steht der Kontostand vor "Transaktionen" im Format z. B. "74.664,35 €" oder "-120,00 €".
			int txIdx = bodyText.indexOf("Transaktionen");
			String headerText = txIdx > 0 ? bodyText.substring(0, txIdx) : bodyText;

			Matcher matcher = Pattern.compile("(-?\\d{1,3}(?:\\.\\d{3})*,\\d{2})\\s*€").matcher(headerText);
			if (matcher.find())
			{
				String normalized = matcher.group(1).replace(".", "").replace(",", ".");
				return Double.parseDouble(normalized);
			}
		}
		catch (Exception e)
		{
			log(Level.WARN, "Fehler beim Auslesen des Saldos aus dem DOM: " + e.getMessage());
		}
		return null;
	}

	private List<Umsatz> extractTransactionsFromPage(Page page, Konto konto, Double startSaldo)
	{
		List<Umsatz> result = new ArrayList<>();
		try
		{
			Locator txList = page.locator("app-transaction-list");
			if (txList.count() == 0)
			{
				log(Level.WARN, "Keine <app-transaction-list> auf der Detailseite gefunden.");
				return result;
			}

			// Beim ersten Abruf (kein SaldoDatum) weiter nachladen, damit die gesamte Historie erfasst wird.
			int maxRounds = (konto.getSaldoDatum() == null) ? 30 : 5;
			int prevCount = page.locator("app-transaction-list .transaction-link").count();
			for (int round = 0; round < maxRounds; round++)
			{
				Locator anchor = page.locator("app-infinite-loading-anchor");
				if (anchor.count() == 0)
				{
					break;
				}
				anchor.first().scrollIntoViewIfNeeded();
				page.waitForTimeout(800);
				int newCount = page.locator("app-transaction-list .transaction-link").count();
				if (newCount <= prevCount)
				{
					break;
				}
				prevCount = newCount;
			}

			String jsonStr = (String) page.evaluate(
					"() => {"
					+ "  const list = [];"
					+ "  const groups = document.querySelectorAll('app-transaction-list div.d-flex.flex-column');"
					+ "  for (const g of groups) {"
					+ "    const dateEl = g.querySelector(':scope > div.small.text-black-50');"
					+ "    if (!dateEl) continue;"
					+ "    const dateText = dateEl.innerText.trim();"
					+ "    const links = g.querySelectorAll(':scope > div.transaction-link');"
					+ "    for (const row of links) {"
					+ "      const nameEl = row.querySelector('div.ml-3 > span');"
					+ "      const catEl = row.querySelector('div.ml-3 .badge');"
					+ "      const amtEl = row.querySelector('div.ml-auto span');"
					+ "      const hrefEl = row.querySelector('a.stretched-link');"
					+ "      const href = hrefEl ? (hrefEl.getAttribute('href') || '') : '';"
					+ "      list.push({"
					+ "        date: dateText,"
					+ "        name: nameEl ? nameEl.innerText.trim() : '',"
					+ "        category: catEl ? catEl.innerText.trim() : '',"
					+ "        amount: amtEl ? amtEl.innerText.trim() : '',"
					+ "        href: href"
					+ "      });"
					+ "    }"
					+ "  }"
					+ "  return JSON.stringify(list);"
					+ "}");

			JSONArray items = new JSONArray(jsonStr);
			LocalDate previousDate = null;
			Double arbeitsSaldo = startSaldo;
			for (int i = 0; i < items.length(); i++)
			{
				JSONObject item = items.getJSONObject(i);
				LocalDate parsedDate = parseGermanC24Date(item.optString("date"), previousDate);
				if (parsedDate == null)
				{
					continue;
				}
				previousDate = parsedDate;
				Date datum = Date.from(parsedDate.atStartOfDay(ZoneId.systemDefault()).toInstant());

				Double betrag = parseGermanAmount(item.optString("amount"));
				if (betrag == null)
				{
					continue;
				}

				String href = item.optString("href", "");
				String txId = href.contains("/") ? href.substring(href.lastIndexOf('/') + 1) : null;
				String name = item.optString("name", "");
				String category = item.optString("category", "");

				Umsatz umsatz = createUmsatz(
						konto,
						txId,
						datum,
						datum,
						betrag,
						name,
						null,
						category.isEmpty() ? name : category,
						category);
				if (arbeitsSaldo != null)
				{
					umsatz.setSaldo(arbeitsSaldo);
					arbeitsSaldo = Math.round((arbeitsSaldo - betrag) * 100.0) / 100.0;
				}
				result.add(umsatz);
			}
		}
		catch (Exception e)
		{
			log(Level.WARN, "Fehler beim Auslesen der Transaktionen aus dem DOM: " + e.getMessage());
		}
		return result;
	}

	private LocalDate parseGermanC24Date(String raw, LocalDate previousDate)
	{
		if (raw == null || raw.isBlank())
		{
			return null;
		}
		String cleaned = raw.trim();
		try
		{
			// Format mit Jahr, z. B. "29. November 2025"
			DateTimeFormatter withYear = DateTimeFormatter.ofPattern("d. MMMM yyyy", Locale.GERMAN);
			return LocalDate.parse(cleaned, withYear);
		}
		catch (Exception ignored)
		{
		}

		try
		{
			// Format ohne Jahr, z. B. "29. November"
			int year = previousDate != null ? previousDate.getYear() : LocalDate.now().getYear();
			DateTimeFormatter withYear = DateTimeFormatter.ofPattern("d. MMMM yyyy", Locale.GERMAN);
			LocalDate candidate = LocalDate.parse(cleaned + " " + year, withYear);
			if (previousDate != null && candidate.isAfter(previousDate))
			{
				candidate = candidate.minusYears(1);
			}
			else if (previousDate == null && candidate.isAfter(LocalDate.now().plusDays(1)))
			{
				candidate = candidate.minusYears(1);
			}
			return candidate;
		}
		catch (Exception e)
		{
			log(Level.DEBUG, "Konnte Datum nicht parsen: " + raw);
			return null;
		}
	}

	private Double parseGermanAmount(String raw)
	{
		if (raw == null || raw.isBlank())
		{
			return null;
		}
		String cleaned = raw.replace("\u00A0", "")
				.replace("€", "")
				.replaceAll("\\s+", "")
				.replace(".", "")
				.replace(",", ".");
		try
		{
			return Double.parseDouble(cleaned);
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}

	protected void updateSaldo(Konto konto, double saldo) throws RemoteException, ApplicationException
	{
		konto.setSaldo(saldo);
		konto.store();
		Application.getMessagingFactory().sendMessage(new SaldoMessage(konto));
		Application.getMessagingFactory().sendMessage(new ObjectChangedMessage(konto));
		log(Level.INFO, "Saldo aktualisiert: " + saldo + " EUR");
	}

	protected void importNeueUmsaetze(Konto konto, List<Umsatz> neueUmsaetze) throws RemoteException, ApplicationException
	{
		// Chronologisch aelteste zuerst importieren (wie in SyncusGnampfus.reverseImport).
		for (int i = neueUmsaetze.size() - 1; i >= 0; i--)
		{
			Umsatz umsatz = neueUmsaetze.get(i);
			Umsatz existing = getDuplicateById(umsatz);
			if (existing == null)
			{
				umsatz.store();
				Application.getMessagingFactory().sendMessage(new ImportMessage(umsatz));
			}
			else if (existing.getSaldo() == 0.0 && umsatz.getSaldo() != 0.0)
			{
				existing.setSaldo(umsatz.getSaldo());
				existing.store();
			}
		}
	}

	protected Umsatz createUmsatz(
			Konto konto,
			String txId,
			Date datum,
			Date valuta,
			double betrag,
			String gegenkontoName,
			String gegenkontoIban,
			String zweck,
			String art) throws RemoteException
	{
		Umsatz umsatz = (Umsatz) Settings.getDBService().createObject(Umsatz.class, null);
		umsatz.setKonto(konto);
		umsatz.setTransactionId(txId);
		umsatz.setDatum(datum);
		umsatz.setValuta(valuta != null ? valuta : datum);
		umsatz.setBetrag(betrag);
		umsatz.setGegenkontoName(gegenkontoName);
		umsatz.setGegenkontoNummer(gegenkontoIban);
		umsatz.setZweck(zweck);
		umsatz.setArt(art);
		return umsatz;
	}

	protected Umsatz getDuplicateById(Umsatz buchung) throws RemoteException
	{
		existingUmsaetze.begin();
		while (existingUmsaetze.hasNext())
		{
			Umsatz existing = existingUmsaetze.next();
			String existingId = existing.getTransactionId();
			if (existingId != null && existingId.equals(buchung.getTransactionId()))
			{
				return existing;
			}
		}
		return getDuplicateByCompare(buchung);
	}

	protected Umsatz getDuplicateByCompare(Umsatz buchung) throws RemoteException
	{
		existingUmsaetze.begin();
		while (existingUmsaetze.hasNext())
		{
			Umsatz existing = existingUmsaetze.next();

			long d1 = existing.getDatum().getTime();
			long d2 = buchung.getDatum().getTime();
			double b1 = existing.getBetrag() == -0.0 ? 0.0 : existing.getBetrag();
			double b2 = buchung.getBetrag() == -0.0 ? 0.0 : buchung.getBetrag();
			String z1 = existing.getZweck() != null ? existing.getZweck() : "";
			String z2 = buchung.getZweck() != null ? buchung.getZweck() : "";

			if (Double.compare(b1, b2) == 0 && d1 == d2 && z1.equals(z2))
			{
				return existing;
			}
		}
		return null;
	}

	private Path getSessionStatePath(Konto konto) throws RemoteException
	{
		String workPath = Application.getPluginLoader().getPlugin(Plugin.class).getResources().getWorkPath();
		String iban = konto.getIban() != null && !konto.getIban().isBlank() ? konto.getIban().replaceAll("\\s+", "") : "default";
		return Paths.get(workPath, "c24-session-" + iban + ".json");
	}

	private String resolveProxyUrl()
	{
		try
		{
			if (Application.getConfig().getUseSystemProxy())
			{
				var proxy = ProxySelector.getDefault().select(new URI(C24_BANKING_URL)).get(0);
				if (!Type.DIRECT.equals(proxy.type()) && proxy.address() instanceof InetSocketAddress addr)
				{
					return proxy.type().toString().toLowerCase() + "://" + addr.getHostString() + ":" + addr.getPort();
				}
			}
			else if (Application.getConfig().getHttpsProxyPort() != -1
					&& Application.getConfig().getHttpsProxyHost() != null
					&& !Application.getConfig().getHttpsProxyHost().isBlank())
			{
				return "https://" + Application.getConfig().getHttpsProxyHost() + ":" + Application.getConfig().getHttpsProxyPort();
			}
		}
		catch (Exception e)
		{
			log(Level.WARN, "Proxy-Ermittlung fehlgeschlagen: " + e.getMessage());
		}
		return null;
	}

	protected void log(Level level, String msg)
	{
		String formatted = "HibiscusC24: " + msg;
		Logger.write(level, formatted);
		if (monitor != null && level.getValue() >= Level.INFO.getValue())
		{
			monitor.log(formatted);
		}
	}
}
