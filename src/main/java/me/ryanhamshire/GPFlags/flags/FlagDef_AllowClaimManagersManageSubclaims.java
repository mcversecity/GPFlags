package me.ryanhamshire.GPFlags.flags;

import me.ryanhamshire.GPFlags.Flag;
import me.ryanhamshire.GPFlags.FlagManager;
import me.ryanhamshire.GPFlags.GPFlags;
import me.ryanhamshire.GPFlags.MessageSpecifier;
import me.ryanhamshire.GPFlags.Messages;
import me.ryanhamshire.GriefPrevention.Claim;
import me.ryanhamshire.GriefPrevention.ClaimPermission;
import me.ryanhamshire.GriefPrevention.GriefPrevention;
import me.ryanhamshire.GriefPrevention.PlayerData;
import me.ryanhamshire.GriefPrevention.ShovelMode;
import me.ryanhamshire.GriefPrevention.events.ClaimPermissionCheckEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.util.BlockIterator;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

/**
 * Lets players with manage trust in a claim create, resize, remove and manage trust in its subclaims,
 * while control of the parent claim itself stays with its owner.
 */
public class FlagDef_AllowClaimManagersManageSubclaims extends FlagDefinition {

    /** Same reach GriefPrevention uses for the claim tool on RIGHT_CLICK_AIR. */
    private static final int SHOVEL_REACH = 100;

    private static Method gpGetTargetBlock;
    private static boolean gpGetTargetBlockResolved;

    public FlagDef_AllowClaimManagersManageSubclaims(FlagManager manager, GPFlags plugin) {
        super(manager, plugin);
    }

    @Override
    public String getName() {
        return FlagManager.CLAIM_MANAGER_MANAGE_SUBCLAIMS_FLAG;
    }

    @Override
    public MessageSpecifier getSetMessage(String parameters) {
        return new MessageSpecifier(Messages.EnabledAllowClaimManagersManageSubclaims);
    }

    @Override
    public MessageSpecifier getUnSetMessage() {
        return new MessageSpecifier(Messages.DisabledAllowClaimManagersManageSubclaims);
    }

    @Override
    public List<FlagType> getFlagType() {
        return Arrays.asList(FlagType.CLAIM, FlagType.DEFAULT);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClaimPermissionCheck(ClaimPermissionCheckEvent event) {
        if (event.getDenialReason() == null) return;

        Player player = event.getCheckedPlayer();
        if (player == null) return;

        Claim claim = event.getClaim();
        ClaimPermission requiredPermission = event.getRequiredPermission();

        // Inside a subclaim: a manager of the parent gets Edit and Manage on the subclaim.
        if (claim.parent != null) {
            if (requiredPermission != ClaimPermission.Edit && requiredPermission != ClaimPermission.Manage) return;
            if (requiredPermission == ClaimPermission.Edit && claim.siegeData != null) return;
            if (!hasFlag(claim) || !hasParentManageTrust(claim, player)) return;

            event.setDenialReason(null);
            return;
        }

        // In the parent claim: only allow the Edit check GP makes when a subdivide-mode shovel click
        // starts or finishes a new subclaim. Corner clicks (resizing the parent) stay owner-only.
        if (requiredPermission != ClaimPermission.Edit) return;
        if (!(event.getTriggeringEvent() instanceof PlayerInteractEvent)) return;

        PlayerInteractEvent interactEvent = (PlayerInteractEvent) event.getTriggeringEvent();
        Action action = interactEvent.getAction();
        if (action != Action.RIGHT_CLICK_BLOCK && action != Action.RIGHT_CLICK_AIR) return;

        PlayerData playerData = GriefPrevention.instance.dataStore.getPlayerData(player.getUniqueId());
        if (playerData.shovelMode != ShovelMode.Subdivide) return;
        if (playerData.lastShovelLocation != null && playerData.claimSubdividing != claim) return;
        if (claim.siegeData != null) return;
        if (!hasFlag(claim) || !hasManageTrust(claim, player)) return;

        // GP lets the shovel work from a distance: on RIGHT_CLICK_AIR it acts on the block the player
        // is aiming at, and getClickedBlock() is null. Resolve that block the same way GP does.
        Block clickedBlock = action == Action.RIGHT_CLICK_AIR
                ? getShovelTargetBlock(player)
                : interactEvent.getClickedBlock();
        if (clickedBlock == null || isClaimCorner(claim, clickedBlock.getLocation())) return;

        event.setDenialReason(null);
    }

    private boolean hasFlag(Claim claim) {
        Location location = claim.getLesserBoundaryCorner();
        if (location == null || location.getWorld() == null) return false;
        Flag flag = getEffectiveFlag(claim, location.getWorld());
        return flag != null;
    }

    private boolean hasParentManageTrust(Claim claim, Player player) {
        return claim.parent != null && hasManageTrust(claim.parent, player);
    }

    private boolean hasManageTrust(Claim claim, Player player) {
        return claim.checkPermission(player, ClaimPermission.Manage, null) == null;
    }

    private boolean isClaimCorner(Claim claim, Location location) {
        Location lesser = claim.getLesserBoundaryCorner();
        Location greater = claim.getGreaterBoundaryCorner();
        boolean xCorner = location.getBlockX() == lesser.getBlockX() || location.getBlockX() == greater.getBlockX();
        boolean zCorner = location.getBlockZ() == lesser.getBlockZ() || location.getBlockZ() == greater.getBlockZ();
        return xCorner && zCorner;
    }

    /**
     * The block GP's claim tool acts on for a RIGHT_CLICK_AIR. Calls GP's own (package-private)
     * PlayerEventHandler.getTargetBlock so the corner check matches GP exactly; falls back to a copy
     * of its logic if that method cannot be reached in this GP version.
     */
    private static @Nullable Block getShovelTargetBlock(Player player) {
        Method method = resolveGpGetTargetBlock();
        if (method != null) {
            try {
                return (Block) method.invoke(null, player, SHOVEL_REACH);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // fall through to the local copy
            }
        }
        try {
            return findTargetBlock(player, SHOVEL_REACH);
        } catch (IllegalStateException e) {
            return null;
        }
    }

    private static synchronized @Nullable Method resolveGpGetTargetBlock() {
        if (!gpGetTargetBlockResolved) {
            gpGetTargetBlockResolved = true;
            try {
                Class<?> handler = Class.forName("me.ryanhamshire.GriefPrevention.PlayerEventHandler",
                        false, GriefPrevention.class.getClassLoader());
                Method method = handler.getDeclaredMethod("getTargetBlock", Player.class, int.class);
                method.setAccessible(true);
                gpGetTargetBlock = method;
            } catch (ReflectiveOperationException | RuntimeException e) {
                gpGetTargetBlock = null;
            }
        }
        return gpGetTargetBlock;
    }

    /** Copy of GriefPrevention 16.18.8's PlayerEventHandler.getTargetBlock. */
    private static Block findTargetBlock(Player player, int maxDistance) throws IllegalStateException {
        Material eyeMaterial = player.getEyeLocation().getBlock().getType();
        boolean passThroughWater = eyeMaterial == Material.WATER;
        BlockIterator iterator = new BlockIterator(player.getLocation(), player.getEyeHeight(), maxDistance);
        Block result = player.getLocation().getBlock().getRelative(BlockFace.UP);
        while (iterator.hasNext()) {
            result = iterator.next();
            Material type = result.getType();
            if (!Tag.REPLACEABLE.isTagged(type) || (!passThroughWater && type == Material.WATER)) return result;
        }
        return result;
    }
}
