package com.robin.magic_realm.components.attribute;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Hashtable;

import javax.swing.ImageIcon;
import javax.swing.JLabel;

import com.robin.general.swing.IconFactory;
import com.robin.general.swing.ImageCache;
import com.robin.magic_realm.components.utility.Constants;
import com.robin.magic_realm.components.wrapper.CharacterWrapper;

public class Badge extends JLabel {
	private static final Stroke thick = new BasicStroke(3);
	
	private ImageIcon icon;
	private String tipText;
	private boolean active = true;
	
	private Badge(ImageIcon icon,String tipText) {
		super(icon);
		this.icon = icon;
		this.tipText = tipText;
		setIcon(icon);
		setToolTipText(tipText);
	}
	public boolean isFamiliar() {
		return tipText.startsWith("FAMILIAR"); // special case
	}
	public boolean isActive() {
		return active;
	}
	public void setActive(boolean active) {
		this.active = active;
		if (active) {
			setIcon(icon);
		}
		else {
			BufferedImage bi = new BufferedImage(icon.getIconWidth(),icon.getIconHeight(),BufferedImage.TYPE_4BYTE_ABGR);
			Graphics2D g = (Graphics2D)bi.getGraphics();
			g.drawImage(icon.getImage(),0,0,null);
			g.setColor(Color.red);
			g.setStroke(thick);
			g.drawLine(0,0,32,32);
			g.drawLine(0,32,32,0);
			setIcon(new ImageIcon(bi));
		}
	}
	
	public static String makeBadgeName(String advantage) {
		int colon = advantage.indexOf(':');
		String iconName = advantage.substring(0,colon).toLowerCase().replace(' ','_');
		return "badges/"+iconName;
	}
	
	private static Hashtable<String,Badge> cached = new Hashtable<>();
	public static Badge getBadge(CharacterWrapper character,String advantage) {
		String key = character.getGameObject().getStringId()+advantage;
		Badge badge = cached.get(key);
		if (badge==null) {
			ImageIcon icon;
			if (character.getGameObject().hasThisAttribute(Constants.CUSTOM_CHARACTER)) {
				String badgeName = "custom/badges/one"; // default
				for (int n=1;n<=4;n++) {
					String levelKey = "level_"+n;
					ArrayList<String> list = character.getGameObject().getAttributeList(levelKey,"advantages");
					if (list!=null && list.contains(advantage)) {
						badgeName = character.getGameObject().getAttribute(levelKey,"badge_icon");
						break;
					}
					for (int i=1;i<=2;i++) {
						levelKey = "level_"+n+"_"+i;
						list = character.getGameObject().getAttributeList(levelKey,"advantages");
						if (list!=null && list.contains(advantage)) {
							badgeName = character.getGameObject().getAttribute(levelKey,"badge_icon");
							break;
						}
					}
				}
				icon = ImageCache.getIcon(badgeName);
			}
			else {
				icon = ImageCache.getIcon(makeBadgeName(advantage));
			}
			badge = new Badge(icon,advantage);
			cached.put(key,badge);
		}
		return badge;
	}

	public static Badge getGuildBadge(CharacterWrapper character) {
		String guildBadgeName = character.getCurrentGuildBadgeName();
		if (guildBadgeName == null) return null;

		String guild = character.getCurrentGuild();
		int level = character.getCurrentGuildLevel();
		String levelName = character.getCurrentGuildLevelName();
		ImageIcon baseIcon = ImageCache.getIcon("badges/" + guildBadgeName);

		StringBuilder tip = new StringBuilder("<html><b>").append(levelName).append("</b>");

		if ("fighters".equals(guild)) {
			tip.append("<br>* Extra ALERT phase each day.");
			if (level >= 2) {
				tip.append("<br>* Extra REST phase each day.");
			}
			if (level >= 3) {
				tip.append("<br>* Attack sharpness stars ignore armor.");
			}
			if (level >= 4) {
				tip.append("<br>* One FIGHT chit effort reduced.");
			}
			tip.append("<br><br>* Guild services access according to level.");
			tip.append("<br><br>Click badge for more information.");
		}
		else if ("magic".equals(guild)) {
			tip.append("<br>* −1 Reading Runes DRM.");
			if (level >= 2) {
				tip.append("<br>* Extra ENCHANT phase each day.");
			}
			if (level >= 3) {
				tip.append("<br>* Unspent Alerted magic chits do not fatigue.");
			}
			if (level >= 4) {
				tip.append("<br>* One MAGIC chit type permanently changed.");
			}
			tip.append("<br><br>* Guild services access according to level.");
			tip.append("<br><br>Click badge for more information.");
		}
		else if ("thieves".equals(guild)) {
			// L1+ permanent benefit (all member levels)
			tip.append("<br>* −1 Stealing DRM.");
			if (level >= 2) {
				tip.append("<br>* Extra HIDE phase each day.");
			}
			// L3+ benefit
			if (level >= 3) {
				tip.append("<br>* May target other characters with CvC STEAL combat sequence actions.");
			}
			if (level >= 4) {
				tip.append("<br>* One MOVE chit effort reduced.");
			}
			// Unlock learned service
			if (character.getGameObject().hasThisAttribute(Constants.GUILD_UNLOCK_LEARNED)) {
				tip.append("<br>* Can unlock any locked Treasure or Treasure Site");
			}
			tip.append("<br><br>* Guild services access according to level.");
			tip.append("<br><br>Click badge for more information.");
			// Active Disguise service
			String disguiseExpiry = character.getGameObject().getThisAttribute(Constants.THIEVES_GUILD_DISGUISE);
			if (disguiseExpiry != null && !disguiseExpiry.isEmpty()) {
				tip.append("<br><i>+ Disguise active: Enemies treated as Unfriendly for Steal (expires day ").append(disguiseExpiry).append(")</i>");
			}
		}
		tip.append("</html>");

		// Overlay "+" on the badge icon when a temporary service benefit is active
		boolean tempBenefitActive = "thieves".equals(guild)
				&& character.getGameObject().hasThisAttribute(Constants.THIEVES_GUILD_DISGUISE);
		if (tempBenefitActive) {
			ImageIcon plusIcon = IconFactory.findIcon("icons/plus.gif");
			int w = baseIcon.getIconWidth();
			int h = baseIcon.getIconHeight();
			BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_4BYTE_ABGR);
			Graphics2D g = bi.createGraphics();
			g.drawImage(baseIcon.getImage(), 0, 0, null);
			if (plusIcon != null) {
				g.drawImage(plusIcon.getImage(), w - plusIcon.getIconWidth(), 0, null);
			}
			g.dispose();
			return new Badge(new ImageIcon(bi), tip.toString());
		}
		return new Badge(baseIcon, tip.toString());
	}
	public static Badge getGuildPledgeBadge(CharacterWrapper character) {
		String guild = character.getCurrentGuild(false);
		if (guild == null || !character.hasGuildJoinRequirement()) return null;
		boolean trainingActive =
			character.getGameObject().hasThisAttribute(Constants.FIGHTERS_GUILD_TRAINING) ||
			character.getGameObject().hasThisAttribute(Constants.MAGIC_GUILD_TRAINING) ||
			character.getGameObject().hasThisAttribute(Constants.THIEVES_GUILD_TRAINING);
		String expires = character.getGameObject().getThisAttribute(Constants.GUILD_TRAINING_EXPIRES);
		String expiry = (trainingActive && expires != null && !expires.isEmpty()) ? " (training active, expires day "+expires+")" : (trainingActive ? " (training active)" : "");
		String tip = capitalize(guild)+" Guild Pledge — join requirement pending"+expiry;
		ImageIcon baseIcon = ImageCache.getIcon("badges/"+guild+"_pledge");
		if (!trainingActive) return new Badge(baseIcon, tip);
		// Overlay the green "+" in the upper-right corner of the pledge badge
		ImageIcon plusIcon = IconFactory.findIcon("icons/plus.gif");
		int w = baseIcon.getIconWidth();
		int h = baseIcon.getIconHeight();
		BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_4BYTE_ABGR);
		Graphics2D g = bi.createGraphics();
		g.drawImage(baseIcon.getImage(), 0, 0, null);
		if (plusIcon != null) {
			int pw = plusIcon.getIconWidth();
			int ph = plusIcon.getIconHeight();
			g.drawImage(plusIcon.getImage(), w - pw, 0, null);
		}
		g.dispose();
		return new Badge(new ImageIcon(bi), tip);
	}
	public static Badge getGuildTrainingBadge(CharacterWrapper character) {
		// Training state is now shown as a "+" overlay on the pledge badge; return null to avoid duplication.
		return null;
	}
	private static String capitalize(String s) {
		if (s == null || s.isEmpty()) return s;
		return Character.toUpperCase(s.charAt(0)) + s.substring(1);
	}
	public static void clearBadgeCache() {
		cached.clear();
	}
}