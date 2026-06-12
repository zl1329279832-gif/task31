package com.ozm.tmall.web;

import com.ozm.tmall.comparator.*;
import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.entity.service.*;
import com.ozm.tmall.util.Result;
import org.apache.commons.lang.math.RandomUtils;
import org.apache.shiro.SecurityUtils;
import org.apache.shiro.authc.AuthenticationException;
import org.apache.shiro.authc.UsernamePasswordToken;
import org.apache.shiro.crypto.SecureRandomNumberGenerator;
import org.apache.shiro.crypto.hash.SimpleHash;
import org.apache.shiro.subject.Subject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.HtmlUtils;

import javax.servlet.http.HttpSession;
import java.text.SimpleDateFormat;
import java.util.*;

//前端内容控制器
@RestController
public class ForeRESTController {
    @Autowired
    CategoryService categoryService;
    @Autowired
    ProductService productService;
    @Autowired
    UserService userService;
    @Autowired
    ProductImageService productImageService;
    @Autowired
    PropertyValueService propertyValueService;
    @Autowired
    ReviewService reviewService;
    @Autowired
    OrderItemService orderItemService;
    @Autowired
    OrderService orderService;
    @Autowired
    PromotionService promotionService;
    @Autowired
    CouponService couponService;
    @Autowired
    PurchaseLimitService purchaseLimitService;
    @Autowired(required = false)
    FulfillmentService fulfillmentService;
    @Autowired(required = false)
    PriceProtectionService priceProtectionService;


    //首页映射
    @GetMapping("/forehome")
    public Object home() throws Exception {
        List<Category> cs= categoryService.list();
        productService.fill(cs);
        productService.fillByRow(cs);
        categoryService.removeCategoryFromProduct(cs);
        return cs;
    }

    //注册映射
    @PostMapping("/foreregister")
    public Object register(@RequestBody User user) {
        String name = user.getName();
        String password  =user.getPassword();
        name = HtmlUtils.htmlEscape(name);
        user.setName(name);
        boolean exist = userService.isExist(name);
        if (exist){
            String message ="用户名已经被使用,不能使用";
            return Result.fail(message);
        }else{
            String salt = new SecureRandomNumberGenerator().nextBytes().toString();
            int times = 2;
            String algorithmName = "md5";
            String encodedPassword = new SimpleHash(algorithmName, password, salt, times).toString();
            user.setSalt(salt);
            user.setPassword(encodedPassword);
            userService.add(user);
            return Result.success();
        }
    }

    //登录映射
    @PostMapping("/forelogin")
    public Object login(@RequestBody User userParam, HttpSession session){
        String name =  userParam.getName();
        name = HtmlUtils.htmlEscape(name);
        Subject subject = SecurityUtils.getSubject();
        UsernamePasswordToken token = new UsernamePasswordToken(name,userParam.getPassword());
        try {
            subject.login(token);
            User user = userService.getByName(name);
            session.setAttribute("user", user);
            return Result.success();
        }catch (AuthenticationException e) {
            String message ="账号密码错误";
            return Result.fail(message);
        }
    }

    //产品页映射
    @GetMapping("/foreproduct/{pid}")
    public Object product(@PathVariable("pid") int pid){
        Product product = productService.get(pid);
        List<ProductImage> images_single = productImageService.listSingleProductImages(product);
        List<ProductImage> images_detail = productImageService.listDetailProductImages(product);
        product.setProductSingleImages(images_single);
        product.setProductDetailImages(images_detail);
        List<PropertyValue> propertyValues = propertyValueService.list(product);
        List<Review> reviews = reviewService.list(product);
        productService.setSaleAndReviewNumber(product);
        productImageService.setFirstProdutImage(product);
        Map<String,Object> map= new HashMap<>();
        map.put("product", product);
        map.put("pvs", propertyValues);
        map.put("reviews", reviews);
        return Result.success(map);
    }

    //检查登录映射
    @GetMapping("/forecheckLogin")
    public Object checkLogin( HttpSession session) {
        Subject subject = SecurityUtils.getSubject();
        if (subject.isAuthenticated()){
            return Result.success();
        }else{
            return Result.fail("未登录");
        }
    }

    //分类页面映射
    @GetMapping("/forecategory/{cid}")
    public Object category(@PathVariable int cid,String sort) {
        Category category = categoryService.get(cid);
        productService.fill(category);
        productService.setSaleAndReviewNumber(category.getProducts());
        categoryService.removeCategoryFromProduct(category);
        if(null!=sort){
            switch(sort){
                case "review":
                    Collections.sort(category.getProducts(),new ProductReviewComparator());
                    break;
                case "date" :
                    Collections.sort(category.getProducts(),new ProductDateComparator());
                    break;
                case "saleCount" :
                    Collections.sort(category.getProducts(),new ProductSaleCountComparator());
                    break;
                case "price":
                    Collections.sort(category.getProducts(),new ProductPriceComparator());
                    break;
                case "all":
                    Collections.sort(category.getProducts(),new ProductAllComparator());
                    break;
            }
        }
        return category;
    }

    //搜索结果
    @PostMapping("/foresearch")
    public Object search(@RequestParam("keyword") String keyword){
        if(null==keyword)
            keyword = "";
        List<Product> ps= productService.search(keyword,0,20);
        productImageService.setFirstProdutImages(ps);
        productService.setSaleAndReviewNumber(ps);
        return ps;
    }

    //立即购买映射
    @GetMapping("/forebuyone")
    public Object buyone(@RequestParam("pid") int pid, @RequestParam("num") int num, HttpSession session){
        return buyoneAndAddCart(pid,num,session);
    }

    //加入购物车映射
    @GetMapping("foreaddCart")
    public Object addCart(int pid, int num, HttpSession session) {
        int oiid = buyoneAndAddCart(pid,num,session);
        return Result.success(oiid);
    }

    private int buyoneAndAddCart(int pid, int num, HttpSession session) {
        Product p = productService.get(pid);
        User user = (User)session.getAttribute("user");

        // 限购检查
        if (user != null && !purchaseLimitService.checkLimit(user, p, num)) {
            throw new RuntimeException("商品 [" + p.getName() + "] 超出限购数量");
        }

        boolean found = false;
        int oiid = 0;
        List<OrderItem> orderItemList = orderItemService.listByUser(user);
        for(OrderItem orderItem:orderItemList){
            if (orderItem.getProduct().getId()==p.getId()){
                orderItem.setNumber(orderItem.getNumber()+num);
                orderItemService.update(orderItem);
                found = true;
                oiid = orderItem.getId();
                break;
            }
        }
        if (!found){
            OrderItem orderItem = new OrderItem();
            orderItem.setUser(user);
            orderItem.setProduct(p);
            orderItem.setNumber(num);
            orderItemService.add(orderItem);
            oiid = orderItem.getId();
        }
        return oiid;
    }

    //结算页 — 增强: 显示促销预览和可用优惠券
    @SuppressWarnings("unchecked")
    @GetMapping("/forebuy")
    public Object buy(String[] oiid,HttpSession session){
        List<OrderItem> orderItems = new ArrayList<>();
        for (String strid : oiid) {
            int id = Integer.parseInt(strid);
            OrderItem oi= orderItemService.get(id);
            orderItems.add(oi);
        }
        productImageService.setFirstProdutImagesOnOrderItems(orderItems);
        session.setAttribute("ois", orderItems);

        // 计算促销预览
        User user = (User) session.getAttribute("user");
        List<UserCoupon> availableCoupons = null;
        if (user != null) {
            availableCoupons = couponService.getAvailableCoupons(user);
        }
        PromotionContext ctx = promotionService.calculatePromotions(orderItems, user, null);

        float totalOriginal = 0;
        for (OrderItem oi : orderItems) {
            totalOriginal += oi.getProduct().getPromotePrice() * oi.getNumber();
        }
        float totalDiscount = ctx.getTotalDiscount();
        float actualPayment = totalOriginal - totalDiscount;

        Map<String,Object> map = new HashMap<>();
        map.put("orderItems", orderItems);
        map.put("total", totalOriginal);
        map.put("totalDiscount", totalDiscount);
        map.put("actualPayment", actualPayment);
        map.put("discountBreakdown", ctx.getAllDiscounts());
        map.put("availableCoupons", availableCoupons);
        return Result.success(map);
    }

    //购物车
    @GetMapping("/forecart")
    public Object cart(HttpSession session){
        User user = (User)session.getAttribute("user");
        List<OrderItem> orderItemList = orderItemService.listByUser(user);
        productImageService.setFirstProdutImagesOnOrderItems(orderItemList);
        return orderItemList;
    }

    //删除购物车订单项
    @GetMapping("/foredeleteOrderItem")
    public Object deleteOrderItem(@RequestParam("oiid") int oiid,HttpSession session){
        User user =(User)  session.getAttribute("user");
        if(null==user)
            return Result.fail("未登录");
        orderItemService.delete(oiid);
        return Result.success();
    }

    //更新购物车数量
    @GetMapping("/forechangeOrderItem")
    public Object changeOrderItem(@RequestParam("pid")int pid,@RequestParam("num")int num,HttpSession session){
        Product product = productService.get(pid);
        User user  = (User)session.getAttribute("user");
        if(null==user)
            return Result.fail("未登录");
        List<OrderItem> orderItemList = orderItemService.listByUser(user);
        for(OrderItem orderItem:orderItemList){
            if(orderItem.getProduct().getId()==product.getId()){
                orderItem.setNumber(num);
                orderItemService.update(orderItem);
                break;
            }
        }
        return Result.success();
    }

    //创建订单 — 增强: 组合促销结算 + 库存预占
    @SuppressWarnings("unchecked")
    @PostMapping("/forecreateOrder")
    public Object createOrder(@RequestBody OrderCreateRequest request, HttpSession session){
        User user = (User)session.getAttribute("user");
        if (null==user){
            return Result.fail("未登录");
        }

        String orderCode = new SimpleDateFormat("yyyyMMddHHmmssSSS").format(new Date()) + RandomUtils.nextInt(10000);
        Order order = new Order();
        order.setOrderCode(orderCode);
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);
        order.setAddress(request.getAddress());
        order.setPost(request.getPost());
        order.setReceiver(request.getReceiver());
        order.setMobile(request.getMobile());
        order.setUserMessage(request.getUserMessage());

        List<OrderItem> orderItemList = (List<OrderItem>)session.getAttribute("ois");
        if (orderItemList == null || orderItemList.isEmpty()) {
            return Result.fail("订单项为空");
        }

        // 解析选中的优惠券
        List<UserCoupon> selectedCoupons = couponService.resolveUserCoupons(user, request.getCouponIds());

        try {
            SettlementResult result = orderService.createOrderWithSettlement(order, orderItemList, selectedCoupons);
            session.removeAttribute("ois");

            Map<String,Object> map = new HashMap<>();
            map.put("oid", result.getOrderId());
            map.put("total", result.getTotalOriginal());
            map.put("totalDiscount", result.getTotalDiscount());
            map.put("actualPayment", result.getActualPayment());
            return Result.success(map);
        } catch (RuntimeException e) {
            return Result.fail(e.getMessage());
        }
    }

    //支付成功 — 增强: 幂等检查 + 库存确认
    @GetMapping("/forepayed")
    public Object payed(@RequestParam("oid")int oid){
        try {
            boolean firstTime = orderService.processPayment(oid);
            if (!firstTime) {
                return Result.fail("该订单已处理,请勿重复支付");
            }
            Order order = orderService.get(oid);
            return Result.success(order);
        } catch (RuntimeException e) {
            return Result.fail(e.getMessage());
        }
    }

    //获取已购买的订单列表
    @GetMapping("/forebought")
    public Object bought(HttpSession session) {
        User user =(User)  session.getAttribute("user");
        if(null==user)
            return Result.fail("未登录");
        List<Order> os= orderService.listByUserWithoutDelete(user);
        orderService.removeOrderFromOrderItem(os);
        return os;
    }

    //确认收货页
    @GetMapping(value = "/foreconfirmPay")
    public Object confirmPay(int oid){
        Order order = orderService.get(oid);
        orderItemService.fillWithDiscount(order);
        orderService.removeOrderFromOrderItem(order);
        return order;
    }

    //确认收货
    @GetMapping(value = "/foreorderConfirmed")
    public Object orderConfirmed(@RequestParam("oid") int oid) {
        Order order = orderService.get(oid);
        order.setStatus(OrderService.waitReview);
        order.setConfirmDate(new Date());
        orderService.update(order);
        return order;
    }

    //删除订单
    @PutMapping(value = "/foredeleteOrder")
    public Object deleteOrder(@RequestParam("oid") int oid){
        Order o = orderService.get(oid);
        o.setStatus(OrderService.delete);
        orderService.update(o);
        return Result.success();
    }

    //取消订单 — 新增
    @PutMapping("/forecancelOrder")
    public Object cancelOrder(@RequestParam("oid") int oid, HttpSession session) {
        User user = (User) session.getAttribute("user");
        if (null == user) return Result.fail("未登录");
        try {
            boolean cancelled = orderService.cancelOrder(oid);
            if (!cancelled) {
                return Result.fail("订单已支付或已取消,无法取消");
            }
            return Result.success();
        } catch (RuntimeException e) {
            return Result.fail(e.getMessage());
        }
    }

    //获取用户可用优惠券 — 新增
    @GetMapping("/foremyCoupons")
    public Object myCoupons(HttpSession session) {
        User user = (User) session.getAttribute("user");
        if (null == user) return Result.fail("未登录");
        List<UserCoupon> coupons = couponService.getAvailableCoupons(user);
        return Result.success(coupons);
    }

    //领取优惠券 — 新增
    @PostMapping("/foreclaimCoupon")
    public Object claimCoupon(@RequestParam("couponId") int couponId, HttpSession session) {
        User user = (User) session.getAttribute("user");
        if (null == user) return Result.fail("未登录");
        boolean ok = couponService.claimCoupon(user, couponId);
        return ok ? Result.success() : Result.fail("优惠券已领完");
    }

    //检查限购 — 新增
    @GetMapping("/forecheckLimit")
    public Object checkLimit(@RequestParam("pid") int pid,
                             @RequestParam("num") int num,
                             HttpSession session) {
        User user = (User) session.getAttribute("user");
        if (null == user) return Result.fail("未登录");
        Product p = productService.get(pid);
        boolean allowed = purchaseLimitService.checkLimit(user, p, num);
        Map<String, Object> map = new HashMap<>();
        map.put("allowed", allowed);
        return Result.success(map);
    }

    //请求评价
    @GetMapping(value = "/forereview")
    public Object review(@RequestParam("oid") int oid){
        Order order = orderService.get(oid);
        orderItemService.fill(order);
        orderService.removeOrderFromOrderItem(order);
        Product product = order.getOrderItems().get(0).getProduct();
        List<Review> reviews = reviewService.list(product);
        productService.setSaleAndReviewNumber(product);
        Map<String,Object> map = new HashMap<>();
        map.put("p", product);
        map.put("o", order);
        map.put("reviews", reviews);
        return Result.success(map);
    }

    //提交评价
    @PostMapping(value = "/foredoreview")
    public Object doreview(@RequestParam("oid")int oid,
                           @RequestParam("pid")int pid,
                           @RequestParam("content")String content,
                           HttpSession session
                           ){
        Order order = orderService.get(oid);
        order.setStatus(OrderService.finish);
        orderService.update(order);
        content = HtmlUtils.htmlEscape(content);
        Review review = new Review();
        Product product = productService.get(pid);
        User user = (User)session.getAttribute("user");
        review.setProduct(product);
        review.setContent(content);
        review.setCreateDate(new Date());
        review.setUser(user);
        reviewService.add(review);
        return Result.success();
    }

    // ==================== 分阶段履约接口 ====================

    // 部分取消 (待支付订单, 取消部分订单项)
    @PutMapping("/forepartialCancelOrder")
    public Object partialCancelOrder(@RequestParam("oid") int oid,
                                     @RequestParam("itemIds") List<Integer> itemIds,
                                     HttpSession session) {
        User user = (User) session.getAttribute("user");
        if (null == user) return Result.fail("未登录");
        if (fulfillmentService == null) return Result.fail("履约服务不可用");
        try {
            int count = fulfillmentService.partialCancel(oid, itemIds);
            Map<String, Object> map = new HashMap<>();
            map.put("cancelledCount", count);
            return Result.success(map);
        } catch (RuntimeException e) {
            return Result.fail(e.getMessage());
        }
    }

    // 部分退款 (已支付订单)
    @PostMapping("/forepartialRefund")
    public Object partialRefund(@RequestParam("oid") int oid,
                                @RequestBody Map<String, Object> body,
                                HttpSession session) {
        User user = (User) session.getAttribute("user");
        if (null == user) return Result.fail("未登录");
        if (fulfillmentService == null) return Result.fail("履约服务不可用");
        try {
            @SuppressWarnings("unchecked")
            Map<String, Integer> rawItems = (Map<String, Integer>) body.get("items");
            String reason = (String) body.get("reason");
            Map<Integer, Integer> refundItems = new LinkedHashMap<>();
            for (Map.Entry<String, Integer> e : rawItems.entrySet()) {
                refundItems.put(Integer.parseInt(e.getKey()), e.getValue());
            }
            List<OrderItemRefund> refunds = fulfillmentService.partialRefund(oid, refundItems, reason);
            float totalRefund = 0;
            for (OrderItemRefund r : refunds) totalRefund += r.getRefundAmount();
            Map<String, Object> map = new HashMap<>();
            map.put("refunds", refunds.size());
            map.put("totalRefund", totalRefund);
            return Result.success(map);
        } catch (RuntimeException e) {
            return Result.fail(e.getMessage());
        }
    }

    // ==================== 保价接口 ====================

    // 申请保价
    @PostMapping("/forepriceProtectionClaim")
    public Object priceProtectionClaim(@RequestParam("oid") int oid,
                                       @RequestParam("orderItemId") int orderItemId,
                                       HttpSession session) {
        User user = (User) session.getAttribute("user");
        if (null == user) return Result.fail("未登录");
        if (priceProtectionService == null) return Result.fail("保价服务不可用");
        try {
            PriceProtectionClaim claim = priceProtectionService.submitClaim(oid, orderItemId, user);
            Map<String, Object> map = new HashMap<>();
            map.put("claimId", claim.getId());
            map.put("totalClaim", claim.getTotalClaim());
            map.put("priceDifference", claim.getPriceDifference());
            return Result.success(map);
        } catch (RuntimeException e) {
            return Result.fail(e.getMessage());
        }
    }

    // 查看保价差额预览
    @GetMapping("/forepriceProtectionDiff")
    public Object priceProtectionDiff(@RequestParam("orderItemId") int orderItemId,
                                      HttpSession session) {
        User user = (User) session.getAttribute("user");
        if (null == user) return Result.fail("未登录");
        if (priceProtectionService == null) return Result.fail("保价服务不可用");
        float diff = priceProtectionService.calculateProtectionDifference(orderItemId);
        Map<String, Object> map = new HashMap<>();
        map.put("difference", diff);
        return Result.success(map);
    }

    // 查看我的保价申请
    @GetMapping("/foremyProtectionClaims")
    public Object myProtectionClaims(HttpSession session) {
        User user = (User) session.getAttribute("user");
        if (null == user) return Result.fail("未登录");
        if (priceProtectionService == null) return Result.fail("保价服务不可用");
        List<PriceProtectionClaim> claims = priceProtectionService.getClaimsByUser(user);
        return Result.success(claims);
    }
}
