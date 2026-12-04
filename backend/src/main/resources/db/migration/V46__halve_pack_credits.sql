-- Halve the credits (and the bonus) every pack gives; prices stay the same.
-- Fixed values, not credits / 2, so the result does not depend on earlier edits.
-- Past orders keep their own credits snapshot (payment_orders.credits).
UPDATE products SET credits = 150, bonus_credits = 15 WHERE product_key = 'value';
UPDATE products SET credits = 350, bonus_credits = 50 WHERE product_key = 'big';
UPDATE products SET credits = 50,  bonus_credits = 0  WHERE product_key = 'starter';
