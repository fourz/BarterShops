package org.fourz.BarterShops.container.validation;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * Accepts only exact copies of one item (isSimilar: type and all components, amount ignored).
 * Used for EXACT non-stacking shops (#2845), so the chest never holds a look-alike.
 */
public class ExactItemRule implements ValidationRule {

    private final ItemStack template;
    private final ItemStack alsoAllowed;

    public ExactItemRule(ItemStack template) {
        this(template, null);
    }

    /** @param alsoAllowed one more item the chest may hold, e.g. a We Buy shop's price item (#2823) */
    public ExactItemRule(ItemStack template, ItemStack alsoAllowed) {
        this.template = template == null ? null : template.clone();
        this.alsoAllowed = alsoAllowed == null ? null : alsoAllowed.clone();
    }

    @Override
    public ValidationResult validate(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) {
            return ValidationResult.success();
        }
        if (template != null && template.isSimilar(item)) {
            return ValidationResult.success();
        }
        if (alsoAllowed != null && alsoAllowed.isSimilar(item)) {
            return ValidationResult.success();
        }
        return ValidationResult.failure(alsoAllowed != null
                ? "This shop only accepts exact copies of the item it buys, and its price item"
                : "This shop only accepts exact copies of the item it sells", item);
    }

    @Override
    public String getRuleName() {
        return "ExactItemRule";
    }

    @Override
    public String getDescription() {
        return "Only exact copies of the offered item";
    }
}
