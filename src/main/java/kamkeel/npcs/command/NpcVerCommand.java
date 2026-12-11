package kamkeel.npcs.command;

import cpw.mods.fml.relauncher.ReflectionHelper;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.EntityTracker;
import net.minecraft.entity.EntityTrackerEntry;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraft.util.IntHashMap;
import net.minecraft.world.WorldServer;
import noppes.npcs.entity.EntityNPCInterface;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * /npcver: server half of the "invisible NPC" report (PLAN-npcs-invisibles). Any player runs it when an NPC hits
 * them but is not drawn. It logs, for each NPC near the player, whether the EntityTracker sends it to that player,
 * with its position and death state, so the report can be matched by entity id with the client half
 * (/dbro npcver in DbrOptimizer, which also runs this command).
 */
public class NpcVerCommand extends CommandBase {
    private static final Logger LOG = LogManager.getLogger("NpcVer");
    private static final double RADIUS = 64;
    private static final int MAX_NPCS = 64;
    private static final long COOLDOWN_MS = 10_000L;
    private static final Map<UUID, Long> lastUse = new HashMap<>();
    private static boolean reflectionFailed;

    @Override
    public String getCommandName() {
        return "npcver";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/npcver";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 0;
    }

    @Override
    public boolean canCommandSenderUseCommand(ICommandSender sender) {
        return sender instanceof EntityPlayerMP;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (!(sender instanceof EntityPlayerMP))
            return;
        EntityPlayerMP player = (EntityPlayerMP) sender;
        long now = System.currentTimeMillis();
        if (!cooldownOver(player.getUniqueID(), now)) {
            player.addChatMessage(new ChatComponentTranslation("npcver.wait", COOLDOWN_MS / 1000));
            return;
        }

        WorldServer world = player.getServerForPlayer();
        IntHashMap tracked = trackedIds(world.getEntityTracker());
        AxisAlignedBB box = player.boundingBox.expand(RADIUS, RADIUS, RADIUS);
        List<EntityNPCInterface> npcs = new ArrayList<>();
        for (Object o : world.getEntitiesWithinAABB(EntityNPCInterface.class, box))
            npcs.add((EntityNPCInterface) o);
        Collections.sort(npcs, Comparator.comparingDouble(n -> n.getDistanceSqToEntity(player)));

        String id = Long.toString(now, 36);
        LOG.info(String.format(Locale.ROOT, "[NPCVER] id=%s player=%s dim=%d pos=%.1f,%.1f,%.1f ping=%d tps=%.1f npcs=%d",
            id, player.getCommandSenderName(), world.provider.dimensionId, player.posX, player.posY, player.posZ,
            player.ping, tps(), npcs.size()));
        int sent = 0;
        for (int i = 0; i < npcs.size(); i++) {
            EntityNPCInterface npc = npcs.get(i);
            String trk = trackState(tracked, npc, player);
            if ("yes".equals(trk))
                sent++;
            if (i >= MAX_NPCS)
                continue;
            boolean hidden = npc.display.invisibleToList != null && npc.display.invisibleToList.contains(player.getPersistentID());
            LOG.info(String.format(Locale.ROOT,
                "[NPCVER] id=%s e=%d name=%s pos=%.1f,%.1f,%.1f dist=%.1f hp=%.1f killed=%b deathTime=%d trk=%s hiddenTo=%b npcVisible=%d size=%d",
                id, npc.getEntityId(), clean(npc.getCommandSenderName()), npc.posX, npc.posY, npc.posZ,
                npc.getDistanceToEntity(player), npc.getHealth(), npc.isKilled(), npc.deathTime, trk, hidden,
                npc.display.visible, npc.display.modelSize));
        }
        player.addChatMessage(new ChatComponentTranslation("npcver.summary", npcs.size(), sent, id));
    }

    /** One report per player every {@link #COOLDOWN_MS}; old entries are dropped so the map stays small. */
    private static boolean cooldownOver(UUID uuid, long now) {
        Long last = lastUse.get(uuid);
        if (last != null && now - last < COOLDOWN_MS)
            return false;
        if (lastUse.size() > 256) {
            for (Iterator<Long> it = lastUse.values().iterator(); it.hasNext(); )
                if (now - it.next() >= COOLDOWN_MS)
                    it.remove();
        }
        lastUse.put(uuid, now);
        return true;
    }

    /** yes = the tracker sends this NPC to the player; no = it tracks it but not for them; none = not tracked. */
    private static String trackState(IntHashMap tracked, EntityNPCInterface npc, EntityPlayerMP player) {
        if (tracked == null)
            return "?";
        EntityTrackerEntry entry = (EntityTrackerEntry) tracked.lookup(npc.getEntityId());
        if (entry == null)
            return "none";
        return entry.trackingPlayers.contains(player) ? "yes" : "no";
    }

    private static IntHashMap trackedIds(EntityTracker tracker) {
        if (reflectionFailed)
            return null;
        try {
            return ReflectionHelper.getPrivateValue(EntityTracker.class, tracker, "trackedEntityIDs", "field_72794_c");
        } catch (RuntimeException e) {
            reflectionFailed = true;
            LOG.warn("[NPCVER] EntityTracker.trackedEntityIDs not found, trk will be '?'", e);
            return null;
        }
    }

    private static double tps() {
        long[] times = MinecraftServer.getServer().tickTimeArray;
        long sum = 0;
        for (long t : times)
            sum += t;
        double mspt = sum / (double) times.length / 1_000_000D;
        return mspt <= 50D ? 20D : 1000D / mspt;
    }

    /** NPC names are set by staff, but a line break would still split a log line. */
    private static String clean(String s) {
        return s == null ? "" : s.replace('\n', ' ').replace('\r', ' ');
    }
}
