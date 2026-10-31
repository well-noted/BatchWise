package io.github.wellnoted.batchwise.core.cart

import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Product images from the retailers' responses (invented products), and Product JSON from before imageUrl existed. */
class ProductImageTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun walmartTakesTheMediumImageAndOnlyHttps() {
        val body = """{"items":[
            {"itemId":1,"name":"Eggs 12 ct","salePrice":2.5,"thumbnailImage":"https://i5.walmartimages.com/t.jpg","mediumImage":"https://i5.walmartimages.com/m.jpg","largeImage":"https://i5.walmartimages.com/l.jpg"},
            {"itemId":2,"name":"Rice 5 lb","thumbnailImage":"https://i5.walmartimages.com/t2.jpg"},
            {"itemId":3,"name":"Beans","mediumImage":"http://insecure.example/m.jpg"},
            {"itemId":4,"name":"Salt"}]}"""
        val q = WalmartIoItems.parse(body)
        assertEquals(listOf("https://i5.walmartimages.com/m.jpg", "https://i5.walmartimages.com/t2.jpg", null, null), q.map { it.imageUrl })
    }

    @Test
    fun krogerTakesTheFeaturedFrontPictureAtMediumSize() {
        val body = """{"data":[
            {"productId":"1","upc":"1","description":"Eggs","items":[{"size":"12 ct"}],"images":[
              {"perspective":"back","sizes":[{"size":"medium","url":"https://www.kroger.com/product/images/medium/back/1"}]},
              {"perspective":"front","featured":true,"sizes":[{"size":"small","url":"https://www.kroger.com/product/images/small/front/1"},{"size":"medium","url":"https://www.kroger.com/product/images/medium/front/1"}]}]},
            {"productId":"2","upc":"2","description":"Rice","images":[{"perspective":"front","sizes":[{"size":"xlarge","url":"http://x/y"}]}]},
            {"productId":"3","upc":"3","description":"Salt"}]}"""
        val q = KrogerApi.parseProducts(body)
        assertEquals("https://www.kroger.com/product/images/medium/front/1", q[0].imageUrl)
        assertNull(q[1].imageUrl, "not https")
        assertNull(q[2].imageUrl)
    }

    @Test
    fun aProductSavedBeforeImageUrlStillReadsAndNullIsLeftAsNull() {
        val old = """{"foodId":"rice","storeId":"walmart","name":"Rice","packageQuantity":{"amount":5.0,"unit":"LB"},"sku":"9"}"""
        val p = json.decodeFromString(Product.serializer(), old)
        assertNull(p.imageUrl)
        val withImage = p.copy(imageUrl = "https://i5.walmartimages.com/m.jpg")
        assertEquals(withImage, json.decodeFromString(Product.serializer(), json.encodeToString(Product.serializer(), withImage)))
        assertEquals(Product("rice", "walmart", "Rice", Quantity(5.0, MeasureUnit.LB), sku = "9"), p)
    }
}
