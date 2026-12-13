package com.robin.magic_realm.RealmSpeak;

import java.awt.BorderLayout;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.File;
import java.util.*;
import java.util.logging.Logger;

import javax.swing.*;
import javax.swing.event.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableColumn;

import com.robin.game.objects.GameObject;
import com.robin.game.objects.GamePool;
import com.robin.game.server.*;
import com.robin.general.io.SendMail;
import com.robin.general.swing.DieRoller;
import com.robin.general.swing.FlashingButton;
import com.robin.general.util.RandomNumber;
import com.robin.magic_realm.RealmBattle.BattleModel;
import com.robin.magic_realm.RealmBattle.RealmBattle;
import com.robin.magic_realm.components.ClearingDetail;
import com.robin.magic_realm.components.MonsterChitComponent;
import com.robin.magic_realm.components.RealmComponent;
import com.robin.magic_realm.components.TravelerChitComponent;
import com.robin.magic_realm.components.WarningChitComponent;
import com.robin.magic_realm.components.attribute.TileLocation;
import com.robin.magic_realm.components.events.RealmEvents;
import com.robin.magic_realm.components.quest.GamePhaseType;
import com.robin.magic_realm.components.quest.requirement.QuestRequirementParams;
import com.robin.magic_realm.components.swing.RealmLogWindow;
import com.robin.magic_realm.components.store.GuildStore;
import com.robin.magic_realm.components.utility.*;
import com.robin.magic_realm.components.wrapper.*;

public class RealmHostPanel extends JPanel {

	public static final File AUTOSAVEFILE_BIRDSONG = (new File("autosave_birdsong.rsgame")).getAbsoluteFile();
	public static final File AUTOSAVEFILE = (new File("autosave.rsgame")).getAbsoluteFile();
	public static final File INITIALSAVEFILE = (new File("initsave.rsgame")).getAbsoluteFile();

	private static Logger logger = Logger.getLogger(RealmHostPanel.class.getName());

	protected GameHost host;
	protected GameWrapper game;
	protected HostPrefWrapper hostPrefs;

	protected JTable connectionTable;
	protected ArrayList<GameServer> connections;
	protected Hashtable<String,String> playerEmails;
	
	protected JButton killConnectionButton;

	protected ArrayList<ChangeListener> changeListeners;

	private boolean listen;
	private boolean doAutoSave = false;
	// TEMP-DEBUG: last-logged snapshot of updateGameStatePlaying()'s active-chars/playOrder state, so
	// the polling loop only logs on an actual change instead of every tick.
	private String lastLoggedPlayOrderState = null;

	/* It seems to me, the driving force of the game progression is in the updateCharaters method.  Each time a change is detected
	 * in the host (via the GameHostListener) the characters are polled, and the gamestate is checked.  Here's a summary of the
	 * comments below:
	 * 
	 * GAME_STATE_RECORDING (Set at the start of the game)
	 * 		HOSTCHANGE:		all existing players advance one day, all new players get their first day
	 * 		CHANGES:		characterCount>0 && charactersStillRecording==0
	 * 		FINISH:			player order is determined (2 to number of players+1), state goes to GAME_STATE_PLAYING
	 * 
	 * GAME_STATE_PLAYING:
	 * 		HOSTCHANGE:		player order is renumbered, player 1 is notified to start turn
	 * 		CHANGES:		charactersWithPlayOrder==0
	 * 		FINISH:			state goes to GAME_STATE_RESOLVING
	 * 
	 * GAME_STATE_RESOLVING
	 * 		HOSTCHANGE:		combats are resolved one at a time (in what order?)
	 * 		CHANGES:		combats==0
	 * 		FINISH:			advance game day, state goes to GAME_STATE_RECORDING
	 */

	public RealmHostPanel(GameHost host,boolean listen) {
		logger.fine("New Host Started");
		this.host = host;
		this.listen = listen;
		connections = new ArrayList<>(host.getServers());
		playerEmails = new Hashtable<>();
		setup();
		initComponents();
	}
	public boolean isLocal() {
		return !listen;
	}

	public void dropAllConnections() {
		host.killAllOutsideConnections();
		rebuildConnectionList();
	}
	private void rebuildConnectionList() {
		connections.clear();
		connections.addAll(host.getServers());
		connectionTable.revalidate();
		connectionTable.repaint();
	}
	
	private void updateControls() {
		killConnectionButton.setEnabled(connectionTable.getSelectedRow()>0); // not zero, because that's the host!!
	}
	
	private void killSelectedConnection() {
		int selected = connectionTable.getSelectedRow();
		connectionTable.clearSelection();
		GameServer server = connections.get(selected);
		host.killConnection(server);
		rebuildConnectionList();
	}

	public void initComponents() {
		setSize(400, 200);
		setLayout(new BorderLayout());
		
		Box topControls = Box.createHorizontalBox();
		killConnectionButton = new JButton("Kill Selected Connection");
		killConnectionButton.addActionListener(new ActionListener() {
			public void actionPerformed(ActionEvent ev) {
				killSelectedConnection();
			}
		});
		topControls.add(Box.createHorizontalGlue());
		topControls.add(killConnectionButton);
		add(topControls,BorderLayout.NORTH);

		connectionTable = new JTable(new ConnectionTableModel());
		connectionTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
		connectionTable.getSelectionModel().addListSelectionListener(new ListSelectionListener() {
			public void valueChanged(ListSelectionEvent e) {
				updateControls();
			}
		});
		int n = 50;
		TableColumn col = connectionTable.getColumnModel().getColumn(3);
		col.setMinWidth(n);
		col.setMaxWidth(n);
		col.setPreferredWidth(n);
		add(new JScrollPane(connectionTable), "Center");

		host.addGameHostListener(new GameHostListener() {
			public void hostModified(GameHostEvent ev) {
				logger.finer("hostModified");
				rebuildConnectionList();
				if (ev.getNotice()==GameHostEvent.NOTICE_PLAYER_LOGIN) {
					// Clear MIA for the reconnecting player before broadcasting so all clients
					// immediately see them as online rather than showing (Offline) until their submit arrives
					String reconnectingPlayer = ev.getServer().getClientName();
					GamePool pool = new GamePool(RealmObjectMaster.getRealmObjectMaster(host.getGameData()).getPlayerCharacterObjects());
					ArrayList<String> keyVals = new ArrayList<>();
					keyVals.add(CharacterWrapper.NAME_KEY + "=" + reconnectingPlayer);
					ArrayList<GameObject> chars = pool.find(keyVals);
					if (chars != null) {
						for (GameObject aChar : chars) {
							CharacterWrapper reconnectedChar = new CharacterWrapper(aChar);
							reconnectedChar.setMissingInAction(false);
							ArrayList<GameObject> minions = reconnectedChar.getMinions();
							if (minions != null) {
								for (GameObject minion : minions) {
									new CharacterWrapper(minion).setMissingInAction(false);
								}
							}
						}
					}
				}
				// Skip save on NOTICE_NEW_CONNECTION: a bare TCP accept does not change game state,
				// and saving here races with applyChanges() on GameServer threads (uncommitted objects).
				if (ev.getNotice() != GameHostEvent.NOTICE_NEW_CONNECTION) {
					updateGame();
				}
				if (ev.getNotice()==GameHostEvent.NOTICE_NEW_CONNECTION) {
					RealmDirectInfoHolder holder;
					
					// New connections should provide an email
					holder = new RealmDirectInfoHolder(host.getGameData());
					holder.setCommand(RealmDirectInfoHolder.HOST_NEED_EMAIL);
					ev.getServer().addInfoDirect(new InfoObject(ev.getServer().getClientName(),holder.getInfo()));
					
					// New connections need a copy of the detail log!
					ArrayList<String[]> aList = RealmLogWindow.getSingleton().getStringArrayList();
					ArrayList<String> list = new ArrayList<>();
					for (String[] line:aList) {
						list.add(line[0]);
						list.add(line[1]);
					}
					holder = new RealmDirectInfoHolder(host.getGameData());
					holder.setCommand(RealmDirectInfoHolder.HOST_DETAIL_LOG);
					holder.setStrings(list);
					ev.getServer().addInfoDirect(new InfoObject(ev.getServer().getClientName(),holder.getInfo()));
					
					// New connections need the random number generator
					holder = new RealmDirectInfoHolder(host.getGameData());
					holder.setCommand(RealmDirectInfoHolder.RANDOM_NUMBER_GENERATOR);
					holder.setString(RandomNumber.getRandomNumberGenerator().toString());
					ev.getServer().addInfoDirect(new InfoObject(ev.getServer().getClientName(),holder.getInfo()));
				}
				else if (ev.getNotice() == GameHostEvent.NOTICE_PLAYER_LOGIN) {
					String clientName = ev.getServer().getClientName();
					String layoutData = host.retrieveClientLayout(clientName);
					if (layoutData != null) {
						RealmDirectInfoHolder lholder = new RealmDirectInfoHolder(host.getGameData(), clientName);
						lholder.setCommand(RealmDirectInfoHolder.CLIENT_LAYOUT);
						lholder.setString(layoutData);
						ev.getServer().addInfoDirect(new InfoObject(clientName, lholder.getInfo()));
					}
					ArrayList<String> chatHistory = host.getChatHistory();
					if (!chatHistory.isEmpty()) {
						RealmDirectInfoHolder cholder = new RealmDirectInfoHolder(host.getGameData(), clientName);
						cholder.setCommand(RealmDirectInfoHolder.CHAT_HISTORY);
						cholder.setStrings(chatHistory);
						ev.getServer().addInfoDirect(new InfoObject(clientName, cholder.getInfo()));
					}
				}
			}
			
			public void handleHostOnlyInfo(InfoObject io) {
				handleHostOnly(io);
			}

			public void serverLost(GameHostEvent ev) {
				logger.finer("serverLost");
				// Handle lost servers here
				GameServer server = ev.getServer();

				// Find all characters belonging to that server
				GamePool pool = new GamePool(RealmObjectMaster.getRealmObjectMaster(host.getGameData()).getPlayerCharacterObjects());
				ArrayList<String> keyVals = new ArrayList<>();
				keyVals.add(CharacterWrapper.NAME_KEY + "=" + server.getClientName());
				ArrayList<GameObject> chars = pool.find(keyVals);
				if (chars != null && !chars.isEmpty()) {
					for (GameObject aChar : chars) {
						CharacterWrapper lostChar = new CharacterWrapper(aChar);
						if (lostChar.isActive()) {
							lostChar.setMissingInAction(true);
						}
						ArrayList<GameObject> minions = lostChar.getMinions();
						if (minions!=null) {
							for (GameObject minion : minions) {
								CharacterWrapper lostMinion = new CharacterWrapper(minion);
								lostMinion.setMissingInAction(true);
							}
						}
					}
					updateServerData();
				} // else no worries!  They never started a character.
				rebuildConnectionList();
			}
		});
		if (listen) {
			host.startListening(hostPrefs.getGamePort());
			GameConnector connector = host.getConnector();
			add(new JLabel("IP:  " + connector.getIPAddress() + "   Port " + connector.getPort()), "South");
		}
		else {
			add(new JLabel("Not connected"),"South");
		}
		updateControls();
	}
	
	private void handleHostOnly(InfoObject io) {
		RealmDirectInfoHolder holder = new RealmDirectInfoHolder(host.getGameData(),io.getInfo());
		if (RealmDirectInfoHolder.CLIENT_LAYOUT.equals(holder.getCommand())) {
			host.storeClientLayout(holder.getPlayerName(), holder.getString());
		}
		else if (RealmDirectInfoHolder.CLIENT_RESPOND_EMAIL.equals(holder.getCommand())) {
			String player = holder.getPlayerName();
			String email = SendMail.normalizeEmail(holder.getString());
			playerEmails.put(player,email);
			
			// Cycle through all active player characters, and reassign the e-mail (in case it has changed)
			for (GameObject go:getLivingCharacters()) {
				CharacterWrapper character = new CharacterWrapper(go);
				if (player.equals(character.getPlayerName())) {
					character.setPlayerEmail(email);
				}
			}
			
			connectionTable.revalidate();
		}
	}

	public void addChangeListener(ChangeListener listener) {
		if (changeListeners == null) {
			changeListeners = new ArrayList<>();
		}
		changeListeners.add(listener);
	}

	public void removeChangeListener(ChangeListener listener) {
		if (changeListeners != null) {
			changeListeners.remove(listener);
			if (changeListeners.size() == 0) {
				changeListeners = null;
			}
		}
	}

	private void fireStateChanged() {
		if (changeListeners != null) {
			ChangeEvent ev = new ChangeEvent(this);
			for (ChangeListener listener : changeListeners) {
				listener.stateChanged(ev);
			}
		}
	}

	public int getGameState() {
		return game.getState();
	}

	/**
	 * This method is the driving force of the game.  As changes are received by the servers, this method checks the information,
	 * and makes changes if necessary.
	 */
	private synchronized void updateGame() {
		logger.fine("updateGame - start");
		FlashingButton.setFlashEnabled(connections.size() > 1); // enable flashing buttons only if more than one player online
		updateGameState();
		updateServerData();
		fireStateChanged();
		if (doAutoSave) {
			host.getGameData().zipToFile(AUTOSAVEFILE);
			RealmLogWindow.getSingleton().save(AUTOSAVEFILE);
			host.getGameData().zipToFile(AUTOSAVEFILE_BIRDSONG);
			RealmLogWindow.getSingleton().save(AUTOSAVEFILE_BIRDSONG);
			doAutoSave = false;
			logger.fine("Saved file");
		}
		logger.fine("updateGame - done");
	}
	
	private void autoSaveNow() {
		if (hostPrefs.getAutosaveEnabled()) {
			host.getGameData().zipToFile(AUTOSAVEFILE);
			RealmLogWindow.getSingleton().save(AUTOSAVEFILE);
			logger.fine("Saved midday file");
		}
	}

	private void updateGameState() {
		logger.fine("Entering updateGameState");
		RealmCalendar cal = RealmCalendar.getCalendar(host.getGameData());
		// Check the condition that ONLY happens at the beginning of a game: game day is 0
		if (game.getDay()==0) {
			// Determine how many days in the week (DIW)
			int days = cal.getDays(game.getMonth());
			
			// Add a number of days equal to (8-DIW)
			game.setDay(8-days);
			
			boolean freezing = cal.isFreezingWeather(game.getMonth());
			RealmUtility.updateWaterClearings(game.getGameData(),freezing);
			
			logger.fine("Exiting updateGameState");
			return;
		}

		int currentGameState = game.getState();
		if (currentGameState == GameWrapper.GAME_STATE_RECORDING) {
			updateGameStateRecording(cal);
		}
		else if (currentGameState == GameWrapper.GAME_STATE_PLAYING) {
			updateGameStatePlaying();
		}
		else if (currentGameState == GameWrapper.GAME_STATE_RESOLVING) {
			updateGameStateResolving();
		}
		else if (currentGameState == GameWrapper.GAME_STATE_DAYEND) {
			updateGameStateMidnight(cal);
		}
		logger.fine("Exiting updateGameState");
	}
	private void expireGuildTrainingBonus(CharacterWrapper character) {
		String expiryAttr = character.getGameObject().getThisAttribute(Constants.GUILD_TRAINING_EXPIRES);
		if (expiryAttr == null) return;
		int expiryDay;
		try { expiryDay = Integer.parseInt(expiryAttr); } catch (NumberFormatException e) { return; }
		if (game.getDay() >= expiryDay) {
			GuildStore guildStore = character.getCurrentGuildStore(false);
			if (guildStore != null) {
				guildStore.unapplyGuildTrainingBonus(null, character);
			}
			character.getGameObject().removeThisAttribute(Constants.GUILD_TRAINING_EXPIRES);
			character.getGameObject().setThisAttribute(Constants.GUILD_TRAINING_IDLE_DAYS, "0");
		}
	}
	private void expireGuildDisguise(CharacterWrapper character) {
		String expiryAttr = character.getGameObject().getThisAttribute(Constants.THIEVES_GUILD_DISGUISE);
		if (expiryAttr == null) return;
		int expiryDay;
		try { expiryDay = Integer.parseInt(expiryAttr); } catch (NumberFormatException e) { return; }
		if (game.getDay() >= expiryDay) {
			character.getGameObject().removeThisAttribute(Constants.THIEVES_GUILD_DISGUISE);
			System.out.println("[GUILD_TEST:TG-DISGUISE-EXP] "+character.getGameObject().getName()+" Disguise expired on day "+game.getDay());
		}
	}
	private void updateGameStateRecording(RealmCalendar cal) { // BIRDSONG
		logger.fine("BIRDSONG");
		int recordingCount = 0;
		ArrayList<GameObject> livingCharacters = getLivingCharacters();
		
		//checkForGameEnd(livingCharacters);
		
		// Land any non-turn-recording denizens now
		RealmObjectMaster rom = RealmObjectMaster.getRealmObjectMaster(host.getGameData());
		rom.resetDenizenObjects();
		ArrayList<GameObject> denizenObjects = rom.getDenizenObjects();
		for (GameObject go:denizenObjects) {
			String blownSpellId = go.getThisAttribute(Constants.BLOWS_TARGET);
			boolean hurricaneWindsEvent = go.hasThisAttribute(Constants.EVENT_HURRICANE_WINDS);
			if (blownSpellId!=null || hurricaneWindsEvent || go.hasThisAttribute(Constants.LAND_FIRST)) {
				RealmComponent rc = RealmComponent.getRealmComponent(go);
				if (!rc.getGameObject().hasThisAttribute(Constants.DEAD) && !rc.isCharacter() && !rc.isHiredLeader()) {
					// Land now!
					TileLocation current = rc.getCurrentLocation();
					if (current!=null) {
						ArrayList<Integer> possibleClearings = new ArrayList<>();
						for (ClearingDetail cl : current.tile.getClearings()) {
							possibleClearings.add(cl.getNum());
						}
						while(current.clearing==null) {
							if (possibleClearings.size()==0) break;
							int r = possibleClearings.get(RandomNumber.getRandom(possibleClearings.size()));
							if (!current.tile.getClearing(r).isAffectedByViolentWinds()) {
								current.clearing = current.tile.getClearing(r);
							}
							else {
								possibleClearings.remove(r);
							}
						}
						if (current.clearing!=null) {
							current.setFlying(false);
							if (!hostPrefs.hasPref(Constants.HOUSE2_HURRICANE_WINDS_BLOWS_HIRELINGS)) {
								TileLocation loc = rc.getCurrentLocation();
								if (loc.clearing!=null) {
									for (GameObject item : rc.getGameObject().getHold()) {
										RealmComponent itemRc = RealmComponent.getRealmComponent(item);
										if ((itemRc.isHiredOrControlled() || itemRc.isNative() || itemRc.isMonster()) && itemRc.getCurrentLocation().equals(loc)) {
											loc.clearing.add(item, null);
										}
									}
								}
							}
							ClearingUtility.moveToLocation(go,current);
						}
					}
				}
				
				if (blownSpellId!=null) {
					// Regardless, expire the wind spell
					GameObject spellGo = host.getGameData().getGameObject(Long.valueOf(blownSpellId));
					SpellWrapper spell = new SpellWrapper(spellGo);
					spell.expireSpell();
				}
				go.removeThisAttribute(Constants.LAND_FIRST);
			}
		}
		
		for (GameObject characterGo : livingCharacters) {
			CharacterWrapper character = new CharacterWrapper(characterGo);

			if (character.getCurrentMonth() != game.getMonth() || character.getCurrentDay() != game.getDay()) {
				// Must be a new character or new day - set 'em up.
				logger.fine("RealmHostPanel setting up new character or new day: " + character.getCharacterName());
				
				TileLocation current = character.getCurrentLocation();

				// First, see if game is over!
				if (game.isGameOver()) {
					// Mark game over
					character.applyMidnight();
					character.setGameOver(true);
					QuestRequirementParams params = new QuestRequirementParams();
					character.testQuestRequirements((JFrame) SwingUtilities.getWindowAncestor(this), params);
					if (hostPrefs.hasPref(Constants.SR_DEDUCT_VPS) && !hostPrefs.hasPref(Constants.EXP_DEVELOPMENT_SR)) {
						character.addPenaltyVps();
					}
				}
				else if (current!=null && !character.isGone()) {
					// Setup BIRDSONG
					character.setDoRecord(true);
					expireGuildTrainingBonus(character);
					expireGuildDisguise(character);
					character.setCurrentMonth(game.getMonth());
					character.setCurrentDay(game.getDay());
					character.setBasicPhases(cal.getBasicPhases(game.getMonth()));
					character.setSunlightPhases(cal.getSunlightPhases(game.getMonth()));
					character.setShelteredPhases(cal.getShelteredPhases(game.getMonth()));
					character.setMountainMoveCost(cal.getMountainMoveCost(game.getMonth()));
					character.startNewDay(cal,hostPrefs);
					character.drainPostQuestParams(null);
					
					character.distributeMonsterControlInCurrentClearing();
					
//						if (game.getTurnCount()>1 && game.getDay()==1) {
//							// New month (other than first).  Update VPs
//							character.updateNewVPRequirement(1);
//						}
				}
			}
			if (character.isDoRecord()) {
				recordingCount++;
			}
		}

		if (livingCharacters.size()==0 || recordingCount == livingCharacters.size()) {
			if (hostPrefs.getAutosaveEnabled()) {
				// Do an auto-save at the start of any day
				doAutoSave = true;
			}
		}
		
		// Extract active characters, so we don't get stuck in an infinite loop
		ArrayList<CharacterWrapper> activeCharacters = new ArrayList<>();
		for (GameObject characterGo : livingCharacters) {
			CharacterWrapper character = new CharacterWrapper(characterGo);
			if (character.isActive()) {
				activeCharacters.add(character);
			}
		}
		
		if (activeCharacters.size() > 0 && recordingCount == 0 && game.getState() != GameWrapper.GAME_STATE_GAMEOVER) { // FINISH BIRDSONG, START PLAY
			// Done recording, order players, and start next phase
			logger.fine("Done recording.  Order players and start next phase.");

			// Roll monster die (or dice)
			DieRoller monsterDieRoller = new DieRoller();
			DieRoller nativeDieRoller = new DieRoller();
			int numberOfDice = 1;
			if (hostPrefs.hasPref(Constants.EXP_MONSTER_DIE_PER_SET) && hostPrefs.getMultiBoardEnabled()) {
				numberOfDice = hostPrefs.getMultiBoardCount();
			}
			if (hostPrefs.hasPref(Constants.EXP_DOUBLE_MONSTER_DIE)) {
				numberOfDice = numberOfDice*2;
			}
			
			for (int i=0; i<numberOfDice; i++) {
				monsterDieRoller.addRedDie();
				if (hostPrefs.usesSuperRealm()) {
					nativeDieRoller.addRedDie();
				}
			}
			
			monsterDieRoller.rollDice("Monster Roll");
			/*
			 * DIAGNOSTICS: force the monster die to the configured value every other day, so a chosen
			 * row can be exercised on demand instead of waiting on a 1-in-6 roll.  Alternating days
			 * keeps the "nothing matches today" path covered too.  Blank field = leave rolls alone.
			 */
			String forcedDie = hostPrefs.getDiagnosticMonsterDie();
			if (DebugUtility.isDiagnostics() && forcedDie!=null && forcedDie.trim().length()>0 && (game.getDay()%2)==1) {
				int forced = -1;
				try { forced = Integer.parseInt(forcedDie.trim()); } catch(NumberFormatException ex) { /* leave rolls alone */ }
				if (forced>=1 && forced<=6) {
					for (int i=0;i<monsterDieRoller.getNumberOfDice();i++) {
						monsterDieRoller.setValue(i,forced);
					}
					DebugUtility.diag("[DIAG] forced Monster Die to "+forced+" for day "+game.getDay()
						+" ("+monsterDieRoller.getNumberOfDice()+" die/dice)");
					host.broadcast("host","DIAGNOSTICS: Monster Die forced to "+forced+" for testing.");
				}
			}
			game.setMonsterDie(monsterDieRoller);
			host.broadcast("host","Monster Die roll is "+monsterDieRoller.getDescription(false));
			if (hostPrefs.usesSuperRealm()) {
				nativeDieRoller.rollDice("Native Roll");
				game.setNativeDie(nativeDieRoller);
				host.broadcast("host","Native Die roll is "+nativeDieRoller.getDescription(false));
			}

			if (hostPrefs.hasPref(Constants.SR_EVENTS)) {
				if (cal.isFirstDayOfAWeek(game.getDay())) {
					RealmEvents.shuffleEvents(host);
				}
				if(game.getDay()>=RealmEvents.firstEventDay || game.getMonth()>=RealmEvents.firstEventMonth) {
					RealmEvents.drawEvent(host);
				}
				RealmEvents.applyBirdsong(host);
				monsterDieRoller = game.getMonsterDie();
				nativeDieRoller = game.getNativeDie();
			}
			
			game.clearRegeneratedDenizens();
			
			if (RealmCalendar.isSeventhDay(game.getDay()) && !hostPrefs.hasPref(Constants.SR_NO_7TH_DAY_REGENERATION)) {
				SetupCardUtility.resetGeneralDwellings(host.getGameData());
				// Reset Denizens on 7th day
				SetupCardUtility.resetDenizens(host.getGameData(), monsterDieRoller.getValue(0), hostPrefs.hasPref(Constants.SR_HORSES_REGENERATION));
				if (monsterDieRoller.getNumberOfDice()>1) {
					SetupCardUtility.resetDenizens(host.getGameData(), monsterDieRoller.getValue(1), hostPrefs.hasPref(Constants.SR_HORSES_REGENERATION));
				}
				if (nativeDieRoller!=null) {
					SetupCardUtility.resetNatives(host.getGameData(), nativeDieRoller.getValue(0));
				}
				if (nativeDieRoller!=null && nativeDieRoller.getNumberOfDice()>1) {
					SetupCardUtility.resetNatives(host.getGameData(), nativeDieRoller.getValue(1));
				}
				
				// for events only
				if (monsterDieRoller.getNumberOfDice()>2) {
					SetupCardUtility.resetDenizens(host.getGameData(), monsterDieRoller.getValue(2), hostPrefs.hasPref(Constants.SR_HORSES_REGENERATION));
				}
				if (nativeDieRoller!=null && nativeDieRoller.getNumberOfDice()>2) {
					SetupCardUtility.resetNatives(host.getGameData(), nativeDieRoller.getValue(2));
				}
			}

			// Expansion:  generated monsters and travelers propagate once, and THEN the generators
			// spawn - so newly spawned monsters do not also propagate today.  This replaces the old
			// per-character-turn propagation in SetupCardUtility.summonMonsters().  Unless the host
			// asked for Daylight End, it happens here, before anyone has taken a turn.
			if (!hostPrefs.hasPref(Constants.HOUSE3_TRAVELERS_AND_GM_MOVE_AT_DAYLIGHT_END)) {
				runDailyGeneratorPhase(monsterDieRoller,nativeDieRoller);
			}

			// Figure out who is following who, and determine which characters actually get to move here
			ArrayList<GameObject> allChars = new ArrayList<>(getLivingCharacters());
			HashMap<String,String> followHash = new HashMap<>(); // to identify follow cycles
			HashMap<String,CharacterWrapper> charHash = new HashMap<>(); // to identify all characters quickly
			ArrayList<CharacterWrapper> charPool = new ArrayList<>(); // the ultimate list of characters that perform actions
			for (GameObject characterGo : allChars) {
				characterGo.removeThisAttribute(Constants.COMRADE_WILL_BE_FOLLOWED_TODAY);
				CharacterWrapper character = new CharacterWrapper(characterGo);
				if (!character.isGone() && !character.isJustUnhired()) {
					character.setTodaysMonsterRoll(monsterDieRoller);
					character.clearActionFollowers();
					String followId = character.getFollowStringId();
					if (followId!=null) {
						followHash.put(character.getGameObject().getStringId(), followId);
					}
					charHash.put(character.getGameObject().getStringId(), character);
				}
			}
			if (followHash.size() > 0) {
				ArrayList<String> keys = new ArrayList<>(charHash.keySet());
				for (String id : keys) {
					CharacterWrapper character = charHash.get(id);
					String nextFollowId = id;
					String followId = null;
					boolean cancelFollow = false;
					while ((nextFollowId = followHash.get(nextFollowId)) != null) {
						if (nextFollowId.equals(id)) {
							cancelFollow = true;
							followId = null; // Cancel follow when cycles back to name
							break;
						}
						followId = nextFollowId;
					}
					if (followId != null) {
						// Following someone, so add as an action follower, and leave out of the charPool
						CharacterWrapper followee = charHash.get(followId);
						followee.addActionFollower(character);
					}
					else if (!cancelFollow) {
						// Not following?  Get a normal turn (assuming not a familiar)
						charPool.add(character);
					}
				}
			}
			else {
				// No following?  Everyone gets a normal turn.
				charPool.addAll(charHash.values());
			}
			
			// Randomize the character order
			ArrayList<CharacterWrapper> randPool = new ArrayList<>();
			while (!charPool.isEmpty()) {
				int r = RandomNumber.getRandom(charPool.size());
				randPool.add(charPool.remove(r));
			}
			charPool = randPool;
			
			// Strip out characters that have an ability to choose which turn to take
			ArrayList<CharacterWrapper> prefCharPool = new ArrayList<>(); // the characters who will get to go before anyone else
			for (CharacterWrapper character : charPool) {
				if (character.affectedByKey(Constants.CHOOSE_TURN)) {
					prefCharPool.add(character);
				}
			}
			if (prefCharPool.size()>0) {
				charPool.removeAll(prefCharPool);
				if (prefCharPool.size()>1) {
					CharacterWrapper last = prefCharPool.get(prefCharPool.size()-1);
					last.setLastPreemptivePlayer(true);
				}
			}

			// Add back characters that get to choose their turn
			if (prefCharPool.size()>0) {
				charPool.addAll(0,prefCharPool);
			}

			int order = 2;
			for (Iterator<CharacterWrapper> i = charPool.iterator(); i.hasNext();) {
				CharacterWrapper character = i.next();
				if (character.isMinion()) {
					// Skip the minion - it will be assigned a turn when the owner is assigned a turn
					continue;
				}
				
				ArrayList<GameObject> minions = character.getMinions();
				if (minions!=null) {
					for (GameObject minion : minions) {
						CharacterWrapper minChar = new CharacterWrapper(minion);
						if (minChar.getFollowStringId()==null) {
							if (minChar.canPlay()) {
								// The character has a familiar that is not following anyone, so it goes right
								// before the character.
								minChar.setPlayOrder(order++);
								if (minChar.getPlayerOrdering()==0) {
									minChar.setPlayerOrdering(order++);
								}
							}
							else {
								minChar.setPlayOrder(0);
								minChar.setPlayerOrdering(0);
								minChar.setDoRecord(false);
								minChar.clearCurrentActions();
							}
						}
					}
				}
				
				int playOrder = order++;
				character.setPlayOrder(playOrder);
				character.setPlayerOrdering(playOrder);
				character.setLastPlayer(!i.hasNext());
				// Followers get their "turns" directly AFTER the guide
				boolean first = true;
				for (CharacterWrapper actionFollower : character.getActionFollowers()) {
					if (!first) {
						actionFollower.setNoSummon(true); // Every follower should not summon monsters!  They are a group.
					}
					first = false;

					ArrayList<GameObject> actionFollowerMinions = actionFollower.getMinions();
					if (actionFollowerMinions!=null) {
						for (GameObject minion : actionFollowerMinions) {
							CharacterWrapper minChar = new CharacterWrapper(minion);
							if (minChar.getFollowStringId()==null) {
								// The following character has a familiar that is not following anyone, so it goes right
								// before the character.
								minChar.setPlayOrder(order++);
							}
						}
					}
					
					playOrder = order++;
					actionFollower.setPlayOrder(playOrder);
//						actionFollower.setCombatPlayOrder(playOrder);
				}
			}

			game.setState(GameWrapper.GAME_STATE_PLAYING);
			updateGameState(); // recurse
		}
	}
	private void updateGameStatePlaying() { // DAYTIME
		logger.fine("DAYTIME");
		ArrayList<GameObject> activeCharacters = getLivingCharacters();
		int min = Integer.MAX_VALUE;
		CharacterWrapper postponedChar = null;
		ArrayList<CharacterWrapper> chars = new ArrayList<>();
		for (GameObject characterGo : activeCharacters) {
			CharacterWrapper character = new CharacterWrapper(characterGo);
			if (!character.isJustUnhired()) { // In case a Native HQ is returned to the setup card after a wish result
				int playOrder = character.getPlayOrder();
				if (playOrder > 0) {
					chars.add(character);
					if (playOrder < min) {
						min = playOrder;
					}
				}
				if (playOrder == -1) { // should be the only one who actually postponed, even if multiple chars have the ability
					if (postponedChar!=null) {
						throw new IllegalStateException("There should NEVER be more than ONE postponed character!");
					}
					postponedChar = character;
				}
			}
		}
		// make sure to remove any actionfollowers of postponedChar
		if (postponedChar!=null) {
			chars.removeAll(postponedChar.getActionFollowers());
		}

		// TEMP-DEBUG: log the active-chars/playOrder snapshot only when it actually changes, so
		// stuck/premature/duplicate turn-rotation bugs are visible without flooding the log on every
		// poll tick. Sorted by playOrder so the printed sequence reads as the actual turn order.
		{
			ArrayList<CharacterWrapper> sorted = new ArrayList<>(chars);
			Collections.sort(sorted, new Comparator<CharacterWrapper>() {
				public int compare(CharacterWrapper c1, CharacterWrapper c2) {
					return c1.getPlayOrder() - c2.getPlayOrder();
				}
			});
			StringBuilder snapshot = new StringBuilder();
			for (CharacterWrapper c : sorted) {
				snapshot.append(c.getGameObject().getName()).append("=").append(c.getPlayOrder()).append(",");
			}
			String state = snapshot + "|min=" + (min==Integer.MAX_VALUE ? "none" : min)
				+ "|postponed=" + (postponedChar!=null ? postponedChar.getGameObject().getName() : "none");
			if (!state.equals(lastLoggedPlayOrderState)) {
				DebugUtility.diag("[IPD] updateGameStatePlaying chars=" + state);
				lastLoggedPlayOrderState = state;
			}
		}

		if (chars.size() > 0) {
			// PCT-Flow: this renumbering must stay correct across Batch-NLF-1/End completions
			// (ActionRow.completeFollowerTurnDataOnly() zeroing playOrder directly), not just normal
			// single-character turn completion. See Phasing_Character_Turn_Flow.txt.
			// Was "min == 2" (the exact value left behind when a single character at playOrder==1
			// finishes and nobody else has moved). That assumed characters always finish strictly one
			// at a time in sequence. The released-follower batch system breaks that assumption: it can
			// zero multiple followers' playOrder simultaneously and out of sequence (e.g. releasing
			// playOrder 3 and 4 while playOrder 1 is still mid-turn), which can leave a gap so the
			// minimum jumps straight from 1 to some value > 2 once 1 finishes — "min == 2" then never
			// fires again, permanently stranding whoever holds that now-orphaned higher playOrder (their
			// turn can never begin, since isPlayingTurn() requires playOrder==1). "min > 1" is a strict
			// superset that still fires in the original single-completion case (min transitions 1 -> 2)
			// but also closes any gap left by an out-of-order batch completion.
			if (min > 1) {
				// Autosave anytime a new player is taking their turn
				autoSaveNow();
				
				// Sort, so the list is in player order
				Collections.sort(chars,new Comparator<CharacterWrapper>() {
					public int compare(CharacterWrapper c1,CharacterWrapper c2) {
						return c1.getPlayOrder()-c2.getPlayOrder();
					}
				});
				
				// Check for the condition where ALL remaining chars can CHOOSE_TURN
				boolean allChooseTurn = true;
				for (CharacterWrapper test : chars) {
					if (!test.getGameObject().hasThisAttribute(Constants.CHOOSE_TURN)) {
						allChooseTurn = false;
						break;
					}
				}
				
				if (postponedChar!=null) {
					// Find appropriate slot, starting AFTER next character:
					//	- NOT in front of followers of the next character
					//	- NOT in front of another character with the ability to preempt a turn
					//  - NOT after any minions (which is before the owner of said minions)
					boolean added = false;
					boolean afterMinion = false;
					for (int i=1;i<chars.size();i++) {
						CharacterWrapper test = chars.get(i);
						if (test.getFollowStringId()==null) { // not following
							if (!afterMinion && test.getMinionCount()==0) { // not AFTER a minion or BEFORE a minion keeper
								if (!test.getGameObject().hasThisAttribute(Constants.CHOOSE_TURN)) { // not another preempter
									chars.addAll(i,postponedChar.getActionFollowers());
									chars.add(i,postponedChar);
									added = true;
									if (postponedChar.isLastPreemptivePlayer()) {
										// The last player that can choose a turn has postponed his/her turn
										// This means that there will be a neverending cycle unless the
										// "real" player moves to the front.  Do this now:
										chars.remove(test);
										chars.removeAll(test.getActionFollowers());
										chars.addAll(0,test.getActionFollowers());
										chars.add(0,test);
									}
									break;
								}
							}
						}
						afterMinion = test.isMinion();
					}
					if (!added) {
						// Add 'em to the end if not added
						chars.add(postponedChar);
						chars.addAll(postponedChar.getActionFollowers());
					}
				}
				
				// renumber
				int n=1;
				CharacterWrapper last = null;
				StringBuilder renumbered = new StringBuilder();
				for (CharacterWrapper character : chars) {
					character.setPlayOrder(n);
					renumbered.append(character.getGameObject().getName()).append("=").append(n).append(",");
					if (n==1) {
						sendEmail("It is the "+character.getGameObject().getName()+"'s turn to play.",character.getPlayerName());
					}
					character.setLastPlayer(allChooseTurn); // Will be false unless ALL the players are CHOOSE_TURN players
					if (character.getFollowStringId()==null) { // only count the non-followers
						last = character;
					}
					n++;
				}
				DebugUtility.diag("[IPD] updateGameStatePlaying RENUMBERED -> " + renumbered
					+ " (now playing: " + (chars.isEmpty() ? "none" : chars.get(0).getGameObject().getName()) + ")");
				if (last!=null) {
					last.setLastPlayer(true);
				}
			}
		}
		else {
			// DAYLIGHT END.  The last character has finished its turn but the day is not over yet, so
			// this is still a daylight move - monsters already blocked stay blocked and do not take
			// part, exactly as at Daylight start.  Deliberately before applySunset() and before the
			// state moves to RESOLVING, so it is a daylight event rather than an evening one.
			if (hostPrefs.hasPref(Constants.HOUSE3_TRAVELERS_AND_GM_MOVE_AT_DAYLIGHT_END)) {
				runDailyGeneratorPhase(game.getMonsterDie(),game.getNativeDie());
			}

			// move on to the next game stage here
			for (GameObject characterGo : activeCharacters) {
				CharacterWrapper character = new CharacterWrapper(characterGo);
				character.applySunset();
			}
			
			if (hostPrefs.hasPref(Constants.SR_EVENTS)) {
				RealmEvents.applySunset(host);
			}
			game.setState(GameWrapper.GAME_STATE_RESOLVING);
			sendEmailAll("The day is over, and the game moves into evening combat.");
			
			// Expire Day Spells
			SpellMasterWrapper spellMaster = SpellMasterWrapper.getSpellMaster(host.getGameData());
			spellMaster.expireDaySpells();
			
			ClearingUtility.restoreChitState(host.getGameData());
			// Init combat
			if (hostPrefs.getEnableBattles()) {
				// Init battles, so that RealmBattle.nextCombatAction will work
				RealmBattle.resetCombat(host.getGameData());
				RealmBattle.initCombatOrder(host.getGameData());
			}
			
			// Autosave at the end of all turns (before combat)
			autoSaveNow();
			
			updateGameState(); // recurse
		}
	}
	private void updateGameStateResolving() {
		logger.fine("EVENING");
		autoSaveNow();
		ArrayList<GameObject> activeCharacters = getLivingCharacters();
		for (GameObject go:activeCharacters) {
			CharacterWrapper character = new CharacterWrapper(go);
			TileLocation loc = character.getCurrentLocation();
			if (loc == null || loc.isFlying() || loc.clearing == null) continue;
			for (GameObject item : character.getActiveInventory()) {
				if (item.hasThisAttribute(Constants.SCENTED_BAIT)) {
					for (RealmComponent rc : loc.tile.getAllClearingComponents()) {
						if (rc.isMonster() && !rc.isHiredOrControlled() && !((MonsterChitComponent)rc).isBlocked()) {					
							loc.clearing.add(rc.getGameObject(),null);
						}
					}
				}
			}
		}
		for (GameObject go:activeCharacters) {
			CharacterWrapper character = new CharacterWrapper(go);
			TileLocation loc = character.getCurrentLocation();
			if (loc == null || loc.isFlying() || loc.clearing == null) continue;
			for (GameObject item : character.getActiveInventory()) {
				if (item.hasThisAttribute(Constants.MAGIC_FOOD)) {
					for (RealmComponent rc : loc.tile.getAllClearingComponents()) {
						if (rc.isMonster() && !rc.isHiredOrControlled()) {
							loc.clearing.add(rc.getGameObject(),null);
						}
					}
				}
			}
		}
		if (RealmBattle.newClearingCombat) {
			// Save at the beginning of every separate combat
			RealmBattle.newClearingCombat = false;
			
			sendEmailCombat("Combat has started in your clearing.");
		}
		if (!RealmBattle.nextCombatAction(host,host.getGameData())) {
			// First, see if ANY character is day end trading
			for (GameObject go:activeCharacters) {
				CharacterWrapper character = new CharacterWrapper(go);
				if (hostPrefs.hasPref(Constants.FE_NO_END_OF_DAY_TRADING)) {
					character.setDayEndTradingActive(false);
				}
				else if (character.getWantsDayEndTrades()) {
					character.setBlocked(false);
					character.setDayEndTradingActive(true);
				}
			}
			
			// Move on to the next game stage here
			game.setState(GameWrapper.GAME_STATE_DAYEND);
			updateGameState();
		}
	}
	private void updateGameStateMidnight(RealmCalendar cal) {
		logger.fine("MIDNIGHT");
		boolean doneTrading = true;
		ArrayList<GameObject> activeCharacters = getLivingCharacters();
		for (GameObject go:activeCharacters) {
			CharacterWrapper character = new CharacterWrapper(go);
			character.getGameObject().removeThisAttribute(Constants.NO_COMBAT);
			character.getGameObject().removeThisAttribute(Constants.NO_SUMMONING);
			character.getGameObject().removeThisAttribute(Constants.NO_PROWLING);
			character.getGameObject().removeThisAttribute(Constants.NO_UNHIDE);
			character.getGameObject().removeThisAttribute(Constants.SEARCHED_PIT);
			character.setPlayerOrderingLastRound(character.getPlayerOrdering());
			character.setPlayerOrdering(0);
			if (character.isDayEndTradingActive()) {
				doneTrading = false;
			}
		}
			
		if (!doneTrading) return; // Don't continue if there is still day end trading going on
		
		/*
		 * Unblock all monsters (this might be overkill, but maybe its not a big deal).
		 *
		 * Do NOT filter this query on getGameKeyVals().  Monsters created at runtime - anything a
		 * generator (Pond/Hive/Tomb) spawns through MonsterCreator - are never stamped with the game
		 * keyVals, so a keyVals-scoped query silently skips every one of them.  Their "blocked" flag
		 * was then set once by updateMonsterBlock() and never cleared again, which stopped them both
		 * propagating (SetupCardUtility.chooseGeneratedMonsterMove returns immediately on isBlocked,
		 * and under MONSTER PODS a whole pod holds if any one member is blocked) and prowling (the
		 * prowl loop in summonMonsters excludes blocked monsters) for the rest of the game.
		 * Unblocking a monster is harmless whichever content set it came from, and the isMonster()
		 * test below still keeps non-monsters out.
		 */
		GamePool pool = new GamePool(host.getGameData().getGameObjects());
		for (GameObject go:pool.find(RealmComponent.MONSTER)) {
			RealmComponent rc = RealmComponent.getRealmComponent(go);
			if (rc.isMonster()) {
				MonsterChitComponent monster = (MonsterChitComponent) rc;
				monster.setBlocked(false);
			}
		}

		for (GameObject go:pool.find("guild,color_source")) {
			go.removeThisAttribute("color_source");
		}
		for (GameObject item:pool.find("item,"+Constants.MAGIC_COLOR_BONUS)) {
			item.removeThisAttribute(Constants.MAGIC_COLOR_BONUS_ACTIVE);
		}
		for (GameObject item:pool.find("item,"+Constants.RING)) {
			item.removeThisAttribute(Constants.RING_USED);
		}
		
		// Clean up all tile combat results (PEACE clearings, and WasFatigue results)
		for (GameObject go:RealmObjectMaster.getRealmObjectMaster(host.getGameData()).getTileObjects()) {
			CombatWrapper.clearAllCombatInfo(go);
		}

		// Expire Combat spells, and deenergize permanent spells, uneffect midnight spells
		SpellMasterWrapper spellMaster = SpellMasterWrapper.getSpellMaster(host.getGameData());
		spellMaster.expireCombatSpells();
		spellMaster.deenergizePermanentSpells();
		spellMaster.uneffectTargetsForMidnightSpells(game);
		
		if (hostPrefs.hasPref(Constants.SR_EVENTS)) {
			RealmEvents.expireEvents(host);
		}
		
		testQuestRequirements(activeCharacters, (JFrame) SwingUtilities.getWindowAncestor(this));
		
		// New Day
		int daysToAdd = 1; // default
		int bumpMonth = 0;
		if (RealmCalendar.isSeventhDay(game.getDay())) {
			// Apply new weather here (if using weather)
			if (hostPrefs.isUsingSeasons() && hostPrefs.hasPref(Constants.OPT_WEATHER)) {
				int die = RandomNumber.getDieRoll(6);
				int chit = game.getWeatherChit();
				int result = Math.max(die,chit);
				host.broadcast("host","The weather chit was "+chit+", and the rolled die was "+die+".");
				cal.setWeatherResult(result);
				host.broadcast("host", "The weather for the week is "+cal.getWeatherName(game.getMonth()));
				game.updateWeatherChit();
				host.broadcast("host","A new weather chit was chosen.");
				boolean freezing = cal.isFreezingWeather(game.getMonth());
				RealmUtility.updateWaterClearings(game.getGameData(),freezing);
			}
			
			// When calculating days in the NEXT week, we may be referring to a new month
			bumpMonth = game.getDay()==28?1:0;
			
			// Determine how many days in the week (DIW)
			int days = cal.getDays(game.getMonth()+bumpMonth);
			
			// Add a number of days equal to (8-DIW)
			daysToAdd = 8-days;
		}
		if (hostPrefs.hasPref(Constants.FE_DEADLY_REALM) && bumpMonth == 1) {
			SetupCardUtility.turnMonstersAndNativesDarkSideUp(host.getGameData());
		}
		
		// Decrement all terms of hire
		for (GameObject go : pool.find(hostPrefs.getGameKeyVals() + "," + RealmComponent.OWNER_TERM_OF_HIRE)) {
			RealmComponent rc = RealmComponent.getRealmComponent(go);
			rc.decrementTermOfHire(daysToAdd);
			if (rc.getTermOfHire() == 0) {
				RealmComponent owner = rc.getOwner();
				if (owner.isCharacter()) {
					CharacterWrapper character = new CharacterWrapper(owner.getGameObject());
					character.removeHireling(go);
					host.broadcast("host",character.getGameObject().getName()+" loses "+rc.getGameObject().getName()+" as a hireling (term is up).");
					if (hostPrefs.hasPref(Constants.SR_OPT_REGROUPING) && rc.isNative()) {
						SetupCardUtility.regroupNative(rc,host.getGameData());
					}
				}
				else {
					throw new IllegalStateException("For some reason, " + go.getName() + " is owned by " + owner.getGameObject().getName() + ", which is not a character!!!");
				}
			}
		}
		
		if (hostPrefs.hasPref(Constants.SR_END_OF_MONTH_REGENERATION) && RealmCalendar.isLastDayOfMonth(game.getDay())) {
			SetupCardUtility.resetGeneralDwellings(host.getGameData());
			for (int i = 1; i<=6; i++) {
				SetupCardUtility.resetDenizens(host.getGameData(), i, hostPrefs.hasPref(Constants.SR_HORSES_REGENERATION),false);
				SetupCardUtility.resetNatives(host.getGameData(), i,false);
			}
		}
		if (hostPrefs.hasPref(Constants.SR_END_OF_MONTH_REGENERATION) && RealmCalendar.isLastDayOfMonth(game.getDay())) {
			for (GameObject go:pool.find(hostPrefs.getGameKeyVals() + ",dwelling,warning,general_dwelling,tile_type=W")) {
				GameObject tile = go.getHeldBy();
				if (tile!=null && tile.hasThisAttribute("tile")) {
					ArrayList<GameObject> chits = new ArrayList<>();
					for (GameObject chit : tile.getHold()) {
						if (RealmComponent.getRealmComponent(chit).isWarning()) {
							chits.add(chit);
						}
					}
					for (GameObject chit : chits) {
						chit.add(go);
					}
				}
			}
			
			ArrayList<WarningChitComponent> chits = new ArrayList<>();
			for (GameObject go:pool.find(hostPrefs.getGameKeyVals() + ",chit,warning,tile_type=W")) {
				RealmComponent rc = RealmComponent.getRealmComponent(go);
				if (!rc.isDwelling() && go.hasThisAttribute(RealmComponent.WARNING) && rc instanceof WarningChitComponent) {
					WarningChitComponent chit = (WarningChitComponent)rc;
					chits.add(chit);
				}
			}
			ArrayList<RealmComponent> tiles = new ArrayList<>();
			for (WarningChitComponent chit : chits) {
				chit.setFaceDown();
				chit.getGameObject().removeThisAttribute("seen");
				tiles.add(chit.getHeldBy());
				chit.getHeldBy().getGameObject().remove(chit.getGameObject());
			}
			Collections.shuffle(chits);
			Collections.shuffle(tiles);
			for (int i = 0; i < chits.size(); i++) {
				tiles.get(i).getGameObject().add(chits.get(i).getGameObject());
			}
		}
		
		// Finally, add day(s)
		int month = game.getMonth();
		game.addDay(daysToAdd);
		if (month!=game.getMonth()) {
			game.bumpMapRepaint();
		}
		
		game.clearClientTakenTurn();
		game.setState(GameWrapper.GAME_STATE_RECORDING);
		updateGameState(); // recurse
		host.broadcast("host","========================================");
		host.broadcast("host","Month "+game.getMonth()+", Day "+game.getDay());
		host.broadcast("host","========================================");
		
		if (hostPrefs.hasPref(Constants.OPT_AUTOMATIC_ENCHANTING) && RealmCalendar.isSeventhDay(game.getDay())) {
			RealmUtility.automaticallyEnchantTiles(host.getGameData(),game);
		}
		
		host.broadcast(Constants.BROADCAST_ATTENTION,"");
		sendEmailAll("New day started:  "+"Month "+game.getMonth()+", Day "+game.getDay());
		
		spellMaster.energizePermanentSpells(null,game);
		
		checkForGameEnd(activeCharacters);		
	}
	private void checkForGameEnd(ArrayList<GameObject> livingCharacters) {
		if (hostPrefs.hasPref(Constants.QST_BOOK_OF_QUESTS)) {
			for (GameObject go:livingCharacters) {
				CharacterWrapper character = new CharacterWrapper(go);
				if (character.isCharacter() && character.getAllNonEventQuests().size()>0 && character.getUnfinishedNonEventQuestCount()==0) {
					setGameOver();
					break;
				}
			}
		}
		else if (hostPrefs.hasPref(Constants.EXP_SUDDEN_DEATH)) {
			for (GameObject go:livingCharacters) {
				CharacterWrapper character = new CharacterWrapper(go);
				if (character.isCharacter()) {
					if (character.getTotalScore()>=0 && !character.needsToSetVps()) {
						setGameOver();
						break;
					}
				}
			}
		}
		else if (!hostPrefs.getRequiredVPsOff() && game.getMonth()>hostPrefs.getNumberMonthsToPlay()) {
			setGameOver();
		}
	}
	private void setGameOver() {
		game.setState(GameWrapper.GAME_STATE_GAMEOVER);
		ArrayList<GameObject> livingCharacters = getLivingCharacters();
		for(GameObject go:livingCharacters) {
			RealmComponent rc = RealmComponent.getRealmComponent(go);
			if (rc.isCharacter()) {
				CharacterWrapper character = new CharacterWrapper(go);
				character.setGameOver(true);
				QuestRequirementParams params = new QuestRequirementParams();
				character.testQuestRequirements((JFrame) SwingUtilities.getWindowAncestor(this), params);
				if (hostPrefs.hasPref(Constants.SR_DEDUCT_VPS) && !hostPrefs.hasPref(Constants.EXP_DEVELOPMENT_SR)) {
					character.addPenaltyVps();
				}
			}
		}
		SpellMasterWrapper spellMaster = SpellMasterWrapper.getSpellMaster(host.getGameData());
		spellMaster.expireCombatSpells();
		spellMaster.deenergizePermanentSpells();
	}
	private static void testQuestRequirements(ArrayList<GameObject> livingCharacters, JFrame frame) {
		for (GameObject go:livingCharacters) {
			CharacterWrapper character = new CharacterWrapper(go);
			QuestRequirementParams params = new QuestRequirementParams();
			params.timeOfCall = GamePhaseType.Midnight;
			character.testQuestRequirements(frame, params);
		}
	}
	/**
	 * Run the once-a-day generator phase and publish its summary.  Called from one of two points
	 * depending on HOUSE3_TRAVELERS_AND_GM_MOVE_AT_DAYLIGHT_END: the start of Daylight before anyone has moved, or
	 * the close of Daylight once the last character has finished.  Either way it is still daylight,
	 * and it happens exactly once per day.
	 */
	private void runDailyGeneratorPhase(DieRoller monsterDieRoller,DieRoller nativeDieRoller) {
		SetupCardUtility.DailyGeneratorReport report = SetupCardUtility.runDailyGeneratorPhase(hostPrefs,host.getGameData(),monsterDieRoller,nativeDieRoller);
		if (report==null) return;
		// Broadcast first: this is the permanent record, and it survives the dialog being dismissed
		// (or never arriving, if a client is mid-reconnect).  The dialog only ever shows the latest
		// day - each one closes the one before it - so the log is where an earlier day is found.
		host.broadcast("host","--- "+report.title+" ---");
		for (String line : report.text.split("\n")) {
			if (line.trim().length()>0) {
				host.broadcast("host",line);
			}
		}
		// The About text is composed HERE and shipped with the report, because it describes the rules
		// this game is actually playing under and only the host can read hostPrefs.
		popupToAllPlayers(report.title,report.text,SetupCardUtility.getPropagationAboutText(hostPrefs));
	}
	/**
	 * Pushes a plain informational popup to every connected player (the host player included - the
	 * host runs a client of its own and so has a GameServer in the list).  Uses the standard
	 * RealmDirectInfoHolder POPUP_MESSAGE channel, arriving via RESPOND_DIRECT_INFO and handled by
	 * RealmGameHandler.handleDirectInfo().
	 * <p>
	 * A non-null aboutText adds an About button to the popup, opening a modal explanation - see
	 * RealmUtility.popupMessage(), which treats the fourth string as optional so the three-string
	 * senders elsewhere are unaffected.
	 * <p>
	 * SAFETY: this is only safe because that handler dispatches POPUP_MESSAGE to the EDT with
	 * invokeLater.  handleDirectInfo() itself runs on the receiving client's GameClient networking
	 * thread; showing a modal dialog directly on that thread stops the client polling, and the
	 * server's 10s SO_TIMEOUT then kills the connection ("Broken pipe" / "This client is DEAD!",
	 * every window torn down).  If that invokeLater is ever removed, this method becomes unsafe.
	 * <p>
	 * Sending is non-blocking either way - addInfoDirect only queues, so a player who leaves the
	 * dialog sitting open cannot stall the host or anybody else.
	 */
	private void popupToAllPlayers(String title,String message,String aboutText) {
		ArrayList<String> strings = new ArrayList<>();
		strings.add(title);
		strings.add(message);
		strings.add(""); // no die roller image
		if (aboutText!=null) strings.add(aboutText);
		for (GameServer server : host.getServers()) {
			RealmDirectInfoHolder holder = new RealmDirectInfoHolder(host.getGameData());
			holder.setCommand(RealmDirectInfoHolder.POPUP_MESSAGE);
			holder.setStrings(strings);
			server.addInfoDirect(new InfoObject(server.getClientName(),holder.getInfo()));
		}
	}
	private void sendEmailAll(String message) {
		sendEmail(message,null);
	}
	private void sendEmail(String message,String charName) {
		// Should only send e-mail to those that are offline!
		ArrayList<String> offlineEmails = new ArrayList<>();
		for (GameObject go:getLivingCharacters()) {
			CharacterWrapper character = new CharacterWrapper(go);
			if (charName==null || charName.equals(character.getPlayerName())) { // specific character or all
				if (character.isMissingInAction()) { // offline
					String email = SendMail.normalizeEmail(character.getPlayerEmail());
					if (email.length()>0 && !offlineEmails.contains(email)) { // unique
						offlineEmails.add(email);
					}
				}
			}
		}
		String subtitle = charName==null?"Game Update":("Attention: "+charName);
		sendEmail(subtitle,message,offlineEmails);
	}
	private void sendEmailCombat(String message) {
		ArrayList<String> offlineEmails = new ArrayList<>();
		TileLocation tl = RealmBattle.getCurrentCombatLocation(host.getGameData());
		BattleModel model = RealmBattle.buildBattleModel(tl,host.getGameData());
		for (RealmComponent rc:model.getAllOwningCharacters()) {
			CharacterWrapper character = new CharacterWrapper(rc.getGameObject());
			if (character.isMissingInAction()) { // offline
				String email = SendMail.normalizeEmail(character.getPlayerEmail());
				if (email.length()>0 && !offlineEmails.contains(email)) { // unique
					offlineEmails.add(email);
				}
			}
		}
		sendEmail("Battle Update",message,offlineEmails);
	}
	private void sendEmail(String subtitle,String message,ArrayList<String> emails) {
		if (hostPrefs.isEmailNotifications()) {
			if (emails.size()>0) {
				String error = RealmMail.sendMail(hostPrefs,emails,subtitle,message);
				if (error!=null) {
					host.broadcast("EMAIL ERROR",error);
				}
			}
		}
	}
	
	/**
	 * @return 		a new game if none is found
	 */
	private GameWrapper findGame() {
		GamePool pool = new GamePool(host.getGameData().getGameObjects());
		Collection<GameObject> mrGameObjects = pool.extract(GameWrapper.getKeyVals());
		if (mrGameObjects.size() == 1) {
			GameObject go = mrGameObjects.iterator().next();
			return new GameWrapper(go);
		}
		GameObject go = host.getGameData().createNewObject();
		go.setName(host.getGameTitle());

		game = new GameWrapper(go);
		game.setInitialValues();

		return new GameWrapper(go);
	}

	public void setup() {
		game = findGame();

		hostPrefs = HostPrefWrapper.findHostPrefs(host.getGameData());

		updateServerData();

		if (hostPrefs.getAutosaveEnabled()) {
			host.getGameData().zipToFile(AUTOSAVEFILE);
		}
	}

	private void updateServerData() {
		logger.fine("updateServerData: "+host.getGameData().getDataId()+":"+host.getGameData().getChangeCount());
		if (host.applyChanges(null, host.getGameData().getObjectChanges())) {
//			host.getGameData().commit(); // doing a commit here does a repeat of applyChanges, and that's bad
			host.getGameData().rollback(); // instead, roll these back so they don't get "reapplied"
			logger.fine("Changes after update: "+host.getGameData().getChangeCount()+" <-- better be zero!!");
		}
		else {
			throw new IllegalStateException("Ack!");
		}
	}

	/**
	 * @return		All active (non-dead) characters
	 */
	private ArrayList<GameObject> getLivingCharacters() {
		return RealmUtility.getLivingCharacters(host.getGameData());
	}
	public ArrayList<String> getPlayerNames() {
		ArrayList<String> names = new ArrayList<>();
		for (GameServer server:connections) {
			names.add(server.getClientName());
		}
		return names;
	}

	/**
	 * A table model to show all the active connections
	 */
	private class ConnectionTableModel extends AbstractTableModel {

		protected String[] colNames = {"Player name", "IP Address","email", "Count" };

		public ConnectionTableModel() {
		}

		public int getRowCount() {
			return connections.size();
		}

		public int getColumnCount() {
			return colNames.length;
		}

		public String getColumnName(int col) {
			return colNames[col];
		}

		public Object getValueAt(int row, int col) {
			if (connections != null && row < connections.size()) {
				GameServer server = connections.get(row);
				if (server != null && host != null) {
					switch (col) {
						case 0:
							return server.getClientName();
						case 1:
							return server.getClientIP();
						case 2:
							String clientName = server.getClientName();
							String email = clientName == null ? null : playerEmails.get(null);
							return email == null ? "NA" : email;
						case 3:
							ArrayList<GameObject> c = RealmObjectMaster.getRealmObjectMaster(host.getGameData()).getPlayerCharacterObjects();
							return Integer.valueOf((new GamePool(c)).find(CharacterWrapper.NAME_KEY + "=" + server.getClientName()).size());
					}
				}
			}
			return null;
		}
	}
}