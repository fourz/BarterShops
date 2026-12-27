package org.fourz.BarterShops.container.validation;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * Accepts only exact copies of one item (isSimilar: type and all components, amount ignored).
 * Used for EXACT non-stacking shops (#2845), so the chest never holds a look-alike.
 */
public class ExactItemRule implements ValidationRule {

    private final ItemStack template;

    public ExactItemRule(ItemStack template) {
        this.template = template == null ? null : template.clone();
    }

    @Override
    public ValidationResult validate(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) {
            return ValidationResult.success();
        }
        if (template != null && template.isSimilar(item)) {
            return ValidationResult.success();
        }
        return ValidationResult.failure("This shop only accepts exact copies of the item it sells", item);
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
