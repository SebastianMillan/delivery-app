package com.deliverysl.luxurydelivery.product.service;

import com.deliverysl.luxurydelivery.product.exception.ProductNotFoundException;
import com.deliverysl.luxurydelivery.product.model.Product;

import com.deliverysl.luxurydelivery.product.repository.ProductRepository;
import com.deliverysl.luxurydelivery.utils.BaseServiceImpl;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ProductService extends BaseServiceImpl<Product, Long> {

    private final ProductRepository productRepository;

    public Product findByIdOrThrow(Long id){
        return findOptionalById(id)
                .orElseThrow(() -> new ProductNotFoundException(id));
    }

    @Transactional
    public void deactiveProductById(Long id){
        Product product = findByIdOrThrow(id);
        product.clearAllergens();
        deactivate(id);
    }

}
