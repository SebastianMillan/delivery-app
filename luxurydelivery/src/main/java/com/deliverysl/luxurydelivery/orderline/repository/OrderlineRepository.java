package com.deliverysl.luxurydelivery.orderline.repository;

import com.deliverysl.luxurydelivery.orderline.model.Orderline;
import com.deliverysl.luxurydelivery.utils.BaseRepository;

public interface OrderlineRepository extends BaseRepository<Orderline,Long> {
    boolean existsByProductId(long productId);
}
