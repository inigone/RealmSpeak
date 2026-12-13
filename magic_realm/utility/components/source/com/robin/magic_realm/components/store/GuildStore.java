package com.robin.magic_realm.components.store;

import java.util.ArrayList;

import javax.swing.JFrame;

import com.robin.game.objects.GameObject;
import com.robin.game.objects.GamePool;
import com.robin.general.swing.ButtonOptionDialog;
import com.robin.magic_realm.components.*;
import com.robin.magic_realm.components.swing.RealmComponentOptionChooser;
import com.robin.magic_realm.components.utility.*;
import com.robin.magic_realm.components.wrapper.CharacterWrapper;

public abstract class GuildStore extends Store {
	
	protected CharacterWrapper character;
	
	protected abstract void setupGuildSpecific();
	protected abstract String doGuildService(JFrame frame,int level);
	public void applyGuildBenefit(JFrame frame, CharacterWrapper character, int level) {
		switch (level) {
			case 1: applyGuildBenefit1(frame,character); break;
			case 2: applyGuildBenefit2(frame,character); break;
			case 3: applyGuildBenefit3(frame,character); break;
			case 4: applyGuildBenefit4(frame,character); break;
		}
	}
	public void unapplyAllGuildBenefits(JFrame frame, CharacterWrapper character) {
		for (int i = 1; i <= 4; i++) {
			unapplyGuildBenefit(frame,character,i);
		}
	}
	public void unapplyGuildBenefit(JFrame frame, CharacterWrapper character, int level) {
		switch (level) {
			case 1: unapplyGuildBenefit1(frame,character); break;
			case 2: unapplyGuildBenefit2(frame,character); break;
			case 3: unapplyGuildBenefit3(frame,character); break;
			case 4: unapplyGuildBenefit4(frame,character); break;
		}
	}
	public abstract void applyGuildBenefit1(JFrame frame, CharacterWrapper character);
	public abstract void unapplyGuildBenefit1(JFrame frame, CharacterWrapper character);
	public abstract void applyGuildBenefit2(JFrame frame, CharacterWrapper character);
	public abstract void unapplyGuildBenefit2(JFrame frame, CharacterWrapper character);
	public abstract void applyGuildBenefit3(JFrame frame, CharacterWrapper character);
	public abstract void unapplyGuildBenefit3(JFrame frame, CharacterWrapper character);
	public abstract void applyGuildBenefit4(JFrame frame, CharacterWrapper character);
	public abstract void unapplyGuildBenefit4(JFrame frame, CharacterWrapper character);
	public abstract void applyGuildTrainingBonus(JFrame frame, CharacterWrapper character);
	public abstract void unapplyGuildTrainingBonus(JFrame frame, CharacterWrapper character);
	/** Called at day-end when a guild member ends their turn in this guild's clearing. Returns a log message or null. */
	public String doGuildDayEndService(JFrame frame, CharacterWrapper character) { return null; }
	/** Returns available training options as {trainingKey, displayLabel} pairs for the given character. */
	public abstract ArrayList<String[]> getAvailableTrainings(CharacterWrapper character);
	/** Applies a completed non-pledge service training. Returns a log message or null. */
	public String applyServiceTraining(JFrame frame, CharacterWrapper character, String trainingKey) { return null; }

	public GuildStore(GuildChitComponent guild,CharacterWrapper character) {
		super(guild);
		this.character = character;
		setupStore();
	}

	private void setupStore() {
		setupGuildSpecific();
	}
	
	public String doService(JFrame frame) {
		return doGuildService(frame,character.getCurrentGuildLevel());
	}
	protected GameObject getNewCharacterChit() {
		GameObject go = character.getGameData().createNewObject();
		go.setThisAttribute("character_chit");
		go.setThisAttribute(Constants.CHIT_EARNED);
		CharacterActionChitComponent first = character.getAllChits().get(0);
		go.setThisAttribute("icon_folder",first.getGameObject().getThisAttribute("icon_folder"));
		go.setThisAttribute("icon_type",first.getGameObject().getThisAttribute("icon_type"));
		character.getGameObject().add(go);
		CharacterActionChitComponent chit = (CharacterActionChitComponent)RealmComponent.getRealmComponent(go);
		chit.makeActive();
		return go;
	}
	
	/** True if the character's "this" diemod list already contains an entry matching the given prefix (case-insensitive). */
	protected static boolean hasDiemod(CharacterWrapper character, String prefix) {
		java.util.ArrayList<String> list = character.getGameObject().getThisAttributeList(Constants.DIEMOD);
		if (list == null) return false;
		String lp = prefix.toLowerCase();
		for (String dm : list) {
			if (dm.toLowerCase().startsWith(lp)) return true;
		}
		return false;
	}

	public void chooseFriendlinessGain(JFrame frame) {
		ArrayList<String> list = trader.getGameObject().getThisAttributeList("allies");
		
		GamePool pool = new GamePool(trader.getGameObject().getGameData().getGameObjects());
		RealmComponentOptionChooser chooser = new RealmComponentOptionChooser(frame,"The guild advancement includes one friendliness level for one of the following groups:",false);
		for (String groupName : list) {
			GameObject leader = pool.findFirst("rank=HQ,native="+groupName);
			int rel = character.getRelationship(leader);
			String oldR = RealmUtility.getRelationshipNameFor(rel);
			String newR = RealmUtility.getRelationshipNameFor(rel+1);
			chooser.addGameObject(leader,oldR+" -> "+newR);
		}
		chooser.setVisible(true);
		String selected = chooser.getSelectedText();
		if (selected!=null) {
			GameObject leader = chooser.getFirstSelectedComponent().getGameObject();
			character.changeRelationship(leader,1);
			RealmLogging.logMessage(character.getGameObject().getName(),"+1 friendliness with the "+leader.getThisAttribute("native"));
			System.out.println("[GUILD_TEST:GEN-FRIEND-01] "+character.getGameObject().getName()+" gained friendliness with "+leader.getThisAttribute("native")+" via guild level-up");
		}
	}
}