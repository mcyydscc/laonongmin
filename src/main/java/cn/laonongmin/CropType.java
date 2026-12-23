package cn.laonongmin;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * All vanilla crops this mod can plant.
 * Farmland crops use farmland; nether wart uses soul sand; sugar cane uses dirt / grass / sand
 * next to water.
 */
public enum CropType {
    WHEAT("wheat", "小麦", "小麦种子", Items.WHEAT_SEEDS, Blocks.WHEAT),
    CARROT("carrot", "胡萝卜", "胡萝卜", Items.CARROT, Blocks.CARROTS),
    POTATO("potato", "马铃薯", "马铃薯", Items.POTATO, Blocks.POTATOES),
    BEETROOT("beetroot", "甜菜根", "甜菜种子", Items.BEETROOT_SEEDS, Blocks.BEETROOTS),
    TORCHFLOWER("torchflower", "火把花", "火把花种子", Items.TORCHFLOWER_SEEDS, Blocks.TORCHFLOWER_CROP),
    PITCHER("pitcher", "瓶子草", "瓶子草荚果", Items.PITCHER_POD, Blocks.PITCHER_CROP),
    MELON("melon", "西瓜", "西瓜种子", Items.MELON_SEEDS, Blocks.MELON_STEM),
    PUMPKIN("pumpkin", "南瓜", "南瓜种子", Items.PUMPKIN_SEEDS, Blocks.PUMPKIN_STEM),
    NETHER_WART("nether_wart", "下界疣", "下界疣", Items.NETHER_WART, Blocks.NETHER_WART),
    SUGAR_CANE("sugar_cane", "甘蔗", "甘蔗", Items.SUGAR_CANE, Blocks.SUGAR_CANE);

    private final String id;
    private final String displayName;
    private final String seedName;
    private final Item seed;
    private final Block cropBlock;

    CropType(String id, String displayName, String seedName, Item seed, Block cropBlock) {
        this.id = id;
        this.displayName = displayName;
        this.seedName = seedName;
        this.seed = seed;
        this.cropBlock = cropBlock;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public String seedName() {
        return seedName;
    }

    public Item seed() {
        return seed;
    }

    /** Freshly planted block state (age 0). */
    public BlockState plantedState() {
        return cropBlock.defaultBlockState();
    }

    /** Nether wart is planted on soul sand. */
    public boolean needsSoulSand() {
        return this == NETHER_WART;
    }

    /** Sugar cane is planted on dirt / grass block / sand with water horizontally adjacent to that substrate. */
    public boolean needsWaterAdjacent() {
        return this == SUGAR_CANE;
    }

    public static CropType byId(String id) {
        for (CropType type : values()) {
            if (type.id.equalsIgnoreCase(id)) {
                return type;
            }
        }
        return null;
    }

    public static String idList() {
        StringBuilder sb = new StringBuilder();
        for (CropType type : values()) {
            if (sb.length() > 0) {
                sb.append("、");
            }
            sb.append(type.id);
        }
        return sb.toString();
    }
}
